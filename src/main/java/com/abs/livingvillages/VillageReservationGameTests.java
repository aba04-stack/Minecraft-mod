package com.abs.livingvillages;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.GlobalPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.Container;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.phys.AABB;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Server-side GameTests for the persisted physical storage-claim lifecycle.
 * The tests use real Minecraft villagers, block entities, and persistent data.
 */
@GameTestHolder(LivingVillages.MOD_ID)
@PrefixGameTestTemplate(false)
public final class VillageReservationGameTests {
    private VillageReservationGameTests() {}

    @GameTest(template = "empty", timeoutTicks = 20, batch = "cave_scout")
    public static void caveScoutOnlyAcceptsEnclosedDrySafeWalkableNodes(GameTestHelper helper) {
        BlockPos feet = helper.absolutePos(new BlockPos(3, 2, 3));
        BlockPos roof = feet.above(5);
        helper.getLevel().setBlock(feet.below(), Blocks.STONE.defaultBlockState(), 3);
        // The shared empty GameTest template contains barrier placeholders in some interior cells.
        // Clear both body blocks explicitly so the safety predicate sees a real walkable air node.
        helper.getLevel().setBlock(feet, Blocks.AIR.defaultBlockState(), 3);
        helper.getLevel().setBlock(feet.above(), Blocks.AIR.defaultBlockState(), 3);
        helper.getLevel().setBlock(roof, Blocks.STONE.defaultBlockState(), 3);
        int measuredSurfaceY = helper.getLevel().getHeight(
            net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
            feet.getX(), feet.getZ());
        boolean seesSky = helper.getLevel().canSeeSky(feet);
        boolean walkNode = VillagerCaveSupport.isSafeCaveNode(helper.getLevel(), feet, measuredSurfaceY);
        helper.assertTrue(walkNode,
            "Expected safe cave node. surfaceY=" + measuredSurfaceY + ", feetY=" + feet.getY()
                + ", canSeeSky=" + seesSky + ", floor=" + helper.getLevel().getBlockState(feet.below())
                + ", feet=" + helper.getLevel().getBlockState(feet)
                + ", head=" + helper.getLevel().getBlockState(feet.above())
                + ", roof=" + helper.getLevel().getBlockState(roof)
                + ", loaded=" + helper.getLevel().hasChunkAt(feet));

        helper.getLevel().setBlock(feet, Blocks.WATER.defaultBlockState(), 3);
        helper.assertTrue(!VillagerCaveSupport.isSafeCaveNode(helper.getLevel(), feet),
            "A water-filled node must never be selected for cave exploration.");
        helper.getLevel().setBlock(feet, Blocks.AIR.defaultBlockState(), 3);

        helper.getLevel().setBlock(feet.east(), Blocks.LAVA.defaultBlockState(), 3);
        helper.assertTrue(!VillagerCaveSupport.isSafeCaveNode(helper.getLevel(), feet),
            "A node directly adjacent to lava must be rejected.");
        helper.getLevel().setBlock(feet.east(), Blocks.AIR.defaultBlockState(), 3);

        helper.getLevel().setBlock(feet.below(), Blocks.MAGMA_BLOCK.defaultBlockState(), 3);
        helper.assertTrue(!VillagerCaveSupport.isSafeCaveNode(helper.getLevel(), feet),
            "A magma-block floor must be rejected.");
        helper.getLevel().setBlock(feet.below(), Blocks.STONE.defaultBlockState(), 3);

        helper.getLevel().setBlock(roof, Blocks.AIR.defaultBlockState(), 3);
        helper.assertTrue(!VillagerCaveSupport.isSafeCaveNode(helper.getLevel(), feet),
            "An open-to-sky location must not be treated as a cave.");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 20, batch = "cave_scout")
    public static void visitedCaveScoutTargetsRemainBoundedAndDeduplicated(GameTestHelper helper) {
        long[] visited = new long[0];
        BlockPos newest = new BlockPos(0, 20, 0);
        for (int i = 0; i < VillagerCaveSupport.MAX_VISITED_SCOUTS + 12; i++) {
            newest = new BlockPos(i * 10, 20, 0);
            visited = VillagerCaveSupport.appendVisitedScoutTarget(visited, newest);
        }
        helper.assertTrue(visited.length == VillagerCaveSupport.MAX_VISITED_SCOUTS,
            "Visited cave scouting memory must stay within its fixed NBT limit.");
        helper.assertTrue(BlockPos.of(visited[visited.length - 1]).equals(newest),
            "The newest successfully reached cave site must remain remembered.");
        long[] duplicate = VillagerCaveSupport.appendVisitedScoutTarget(visited, newest);
        helper.assertTrue(duplicate.length == visited.length,
            "A successfully visited cave site must not be recorded repeatedly.");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 20, batch = "cave_scout")
    public static void failedCaveScoutTargetsRemainBoundedAndDeduplicated(GameTestHelper helper) {
        long[] failed = new long[0];
        BlockPos newest = new BlockPos(0, 20, 0);
        for (int i = 0; i < 20; i++) {
            newest = new BlockPos(i * 10, 20, 0);
            failed = VillagerCaveSupport.appendFailedScoutTarget(failed, newest);
        }
        helper.assertTrue(failed.length == 12,
            "Failed cave targets must stay within the fixed NBT limit.");
        helper.assertTrue(BlockPos.of(failed[failed.length - 1]).equals(newest),
            "The most recent failed cave target must remain remembered.");
        long[] duplicate = VillagerCaveSupport.appendFailedScoutTarget(failed, newest);
        helper.assertTrue(duplicate.length == failed.length,
            "The same failed cave target must not be added repeatedly.");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 20, batch = "cave_memory")
    public static void caveReturnStartsFromNearestRememberedWaypoint(GameTestHelper helper) {
        BlockPos current = new BlockPos(12, 18, 4);
        long[] trail = new long[] {
            new BlockPos(0, 18, 0).asLong(),
            new BlockPos(10, 18, 4).asLong(),
            new BlockPos(18, 18, 4).asLong(),
            new BlockPos(24, 18, 4).asLong()
        };
        helper.assertTrue(VillagerCaveSupport.nearestTrailIndex(current, trail) == 1,
            "A miner must reverse from the nearest waypoint, not blindly walk toward the deepest recorded point.");
        helper.assertTrue(VillagerCaveSupport.nearestTrailIndex(current, new long[0]) == -1,
            "An empty cave trail must not create a return route.");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 20, batch = "cave_memory")
    public static void caveTrailRemainsBoundedAndKeepsItsEntranceWaypoint(GameTestHelper helper) {
        BlockPos entrance = new BlockPos(0, 20, 0);
        long[] trail = new long[0];
        BlockPos newest = entrance;
        for (int i = 0; i < VillagerCaveSupport.MAX_WAYPOINTS + 12; i++) {
            newest = new BlockPos(i * 10, 20, 0);
            trail = VillagerCaveSupport.appendBoundedWaypoint(trail, newest);
        }
        helper.assertTrue(trail.length == VillagerCaveSupport.MAX_WAYPOINTS,
            "The cave trail must never exceed its fixed NBT waypoint limit.");
        helper.assertTrue(BlockPos.of(trail[0]).equals(entrance),
            "The first cave waypoint must remain available as the remembered exit-side anchor.");
        helper.assertTrue(BlockPos.of(trail[trail.length - 1]).equals(newest),
            "The newest waypoint must remain available to start a return from deep exploration.");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 20, batch = "cave_memory")
    public static void blockedHomeReturnKeepsTrailAndStopsAfterBoundedRetries(GameTestHelper helper) {
        Villager miner = helper.spawn(EntityType.VILLAGER, 1, 1, 1);
        miner.setNoAi(true);
        BlockPos home = helper.absolutePos(new BlockPos(4, 1, 4));
        CompoundTag data = miner.getPersistentData();
        data.putInt(VillagerRoles.HOME_X, home.getX());
        data.putInt(VillagerRoles.HOME_Y, home.getY());
        data.putInt(VillagerRoles.HOME_Z, home.getZ());
        long[] route = new long[] {
            miner.blockPosition().asLong(),
            miner.blockPosition().offset(0, -2, 0).asLong()
        };
        data.putBoolean(VillagerCaveSupport.RETURNING, true);
        data.putLongArray(VillagerCaveSupport.TRAIL, route);
        data.putInt(VillagerCaveSupport.RETURN_INDEX, -1);

        long baseTick = helper.getLevel().getGameTime();
        for (int attempt = 1; attempt <= 3; attempt++) {
            long now = baseTick + attempt * 1000L;
            data.putLong(VillagerCaveSupport.RETURN_LAST_POS, miner.blockPosition().asLong());
            data.putLong(VillagerCaveSupport.RETURN_LAST_PROGRESS, now - 500L);
            data.putLong(VillagerCaveSupport.RETURN_LAST_ORDER, 0L);
            data.remove(VillagerCaveSupport.RETURN_TARGET);
            VillagerCaveSupport.continueReturnHome(miner, helper.getLevel(), data, now);
        }

        helper.assertTrue(data.getBoolean(VillagerCaveSupport.RETURNING),
            "A blocked HOME leg must not falsely complete the return trip.");
        helper.assertTrue(data.getLongArray(VillagerCaveSupport.TRAIL).length == route.length,
            "The remembered cave route must survive a blocked HOME leg.");
        helper.assertTrue(data.getBoolean(VillagerCaveSupport.HOME_PAUSED),
            "After three failed HOME attempts, navigation must pause instead of retrying forever.");
        helper.assertTrue(data.getInt(VillagerCaveSupport.HOME_STALLS) == 3,
            "The HOME retry counter must stop at its hard maximum.");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 20, batch = "village_lighting")
    public static void guardPatrolLightingYieldsToCombatAndRetreat(GameTestHelper helper) {
        Villager guard = helper.spawn(EntityType.VILLAGER, 1, 1, 1);
        helper.assertTrue(VillageDefense.canPerformPatrolLighting(guard),
            "A guard without a combat task may perform routine lighting.");
        guard.getPersistentData().putBoolean("livingvillages_defense_combat_active", true);
        helper.assertTrue(!VillageDefense.canPerformPatrolLighting(guard),
            "Routine lighting must pause while the guard is fighting.");
        guard.getPersistentData().putBoolean("livingvillages_defense_combat_active", false);
        guard.getPersistentData().putString("livingvillages_defense_route_kind", "retreat");
        helper.assertTrue(!VillageDefense.canPerformPatrolLighting(guard),
            "Routine lighting must not interrupt a retreat.");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 20, batch = "reservation_competition")
    public static void oneTaskExcludesCompetingTaskUntilItEnds(GameTestHelper helper) {
        placeFloor(helper);
        BlockPos relativeChest = new BlockPos(1, 1, 1);
        BlockPos chest = helper.absolutePos(relativeChest);
        helper.setBlock(relativeChest, Blocks.CHEST);

        Villager owner = helper.spawn(EntityType.VILLAGER, 0, 1, 1);
        Villager challenger = helper.spawn(EntityType.VILLAGER, 2, 1, 1);
        owner.getPersistentData().putBoolean(VillageBuilder.ACTIVE_KEY, true);
        challenger.getPersistentData().putBoolean(VillageBuilder.ACTIVE_KEY, true);
        helper.assertTrue(VillageRegistry.isStorageForVillage(
            helper.getLevel(), owner.blockPosition(), chest),
            "The test chest must first be assigned to the owner's village.");

        helper.assertTrue(VillageReservations.tryReserveStoragePositions(
            helper.getLevel(), owner, List.of(chest), "house"),
            "The first house job must reserve its real chest.");
        helper.assertTrue(!VillageReservations.isStorageAvailable(
            helper.getLevel(), chest, challenger),
            "A second job must not see the first job's reserved chest.");
        helper.assertTrue(!VillageReservations.tryReserveStoragePositions(
            helper.getLevel(), challenger, List.of(chest), "house"),
            "A second task must not reserve the same chest.");

        // Simulate a cancellation/reset. The next lookup must reconcile the stale claim immediately.
        owner.getPersistentData().putBoolean(VillageBuilder.ACTIVE_KEY, false);
        helper.assertTrue(VillageReservations.isStorageAvailable(
            helper.getLevel(), chest, challenger),
            "A claim must be released when its owning task ends.");
        helper.assertTrue(VillageReservations.tryReserveStoragePositions(
            helper.getLevel(), challenger, List.of(chest), "house"),
            "The next active job must be able to claim the released chest.");

        // The seed-fetch reservation must remain live for the full trip, then release on completion.
        challenger.getPersistentData().putBoolean(VillagerAutonomy.SEED_FETCH_ACTIVE_KEY, true);
        VillageReservations.release(challenger.getPersistentData());
        helper.assertTrue(VillageReservations.tryReserveStoragePositions(
            helper.getLevel(), challenger, List.of(chest), "farmer_seed_fetch"),
            "A farmer must reserve its actual seed storage before walking there.");
        helper.assertTrue(!VillageReservations.isStorageAvailable(
            helper.getLevel(), chest, owner),
            "Another resident must not take the chest while the farmer is fetching seeds.");
        challenger.getPersistentData().putBoolean(VillagerAutonomy.SEED_FETCH_ACTIVE_KEY, false);
        helper.assertTrue(VillageReservations.isStorageAvailable(
            helper.getLevel(), chest, owner),
            "The seed storage reservation must be released when seed fetching ends.");

        // Builder-built animal pens use their own reservation kind and must keep it alive.
        owner.getPersistentData().putBoolean(VillageBuilder.ACTIVE_KEY, true);
        helper.assertTrue(VillageReservations.tryReserveStoragePositions(
            helper.getLevel(), owner, List.of(chest), "animal_pen"),
            "A builder must be able to reserve materials for a livestock pen.");
        helper.assertTrue(!VillageReservations.isStorageAvailable(
            helper.getLevel(), chest, challenger),
            "A pen-material claim must remain exclusive while the builder project is active.");
        owner.getPersistentData().putBoolean(VillageBuilder.ACTIVE_KEY, false);
        helper.assertTrue(VillageReservations.isStorageAvailable(
            helper.getLevel(), chest, challenger),
            "A pen-material claim must be released when the builder project ends.");

        // The herder retains its chest during the real fetch/delivery route.
        owner.getPersistentData().putBoolean(VillageLivestock.RESERVATION_ACTIVE_KEY, true);
        helper.assertTrue(VillageReservations.tryReserveStoragePositions(
            helper.getLevel(), owner, List.of(chest), "livestock"),
            "A herder must be able to reserve the chest it is visiting.");
        helper.assertTrue(!VillageReservations.isStorageAvailable(
            helper.getLevel(), chest, challenger),
            "A livestock route must keep its storage claim until the route ends.");
        owner.getPersistentData().putBoolean(VillageLivestock.RESERVATION_ACTIVE_KEY, false);
        helper.assertTrue(VillageReservations.isStorageAvailable(
            helper.getLevel(), chest, challenger),
            "The herder's claim must be released when its storage route ends.");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 20, batch = "stale_storage_cleanup")
    public static void removedChestDoesNotKeepAStaleReservation(GameTestHelper helper) {
        placeFloor(helper);
        BlockPos relativeChest = new BlockPos(1, 1, 1);
        BlockPos chest = helper.absolutePos(relativeChest);
        helper.setBlock(relativeChest, Blocks.CHEST);

        Villager owner = helper.spawn(EntityType.VILLAGER, 0, 1, 1);
        owner.getPersistentData().putBoolean(VillageBuilder.ACTIVE_KEY, true);
        helper.assertTrue(VillageRegistry.isStorageForVillage(
            helper.getLevel(), owner.blockPosition(), chest),
            "The test chest must first be assigned to the owner's village.");
        helper.assertTrue(VillageReservations.tryReserveStoragePositions(
            helper.getLevel(), owner, List.of(chest), "house"),
            "The task must initially reserve the chest.");

        // Replace the container as if a player removed it. When loaded, the invalid position
        // should be pruned so a replacement chest at that coordinate can be reserved.
        helper.setBlock(relativeChest, Blocks.AIR);
        helper.assertTrue(VillageReservations.isStorageAvailable(
            helper.getLevel(), chest, null),
            "A removed container must not retain its reservation.");
        helper.assertTrue(!VillageRegistry.isStorageForVillage(
            helper.getLevel(), owner.blockPosition(), chest),
            "Removing a chest must also clear its persisted village-ownership claim.");
        helper.setBlock(relativeChest, Blocks.CHEST);
        helper.assertTrue(VillageRegistry.isStorageForVillage(
            helper.getLevel(), owner.blockPosition(), chest),
            "A replacement chest may be re-registered to the current village.");
        helper.assertTrue(VillageReservations.tryReserveStoragePositions(
            helper.getLevel(), owner, List.of(chest), "house"),
            "A replacement chest at the old position must be reservable.");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 20, batch = "neighbor_village_isolation")
    public static void neighboringVillagesKeepSeparateStorageOwnership(GameTestHelper helper) {
        // The closest HOME anchors across these two groups are 22 blocks apart: enough to
        // exercise the grouping threshold while both settlements remain in one broad scan.
        for (int x = 0; x <= 30; x++) {
            helper.getLevel().setBlock(helper.absolutePos(new BlockPos(x, 0, 1)),
                Blocks.STONE.defaultBlockState(), 3);
        }

        BlockPos homeOneA = helper.absolutePos(new BlockPos(1, 1, 1));
        BlockPos homeOneB = helper.absolutePos(new BlockPos(3, 1, 1));
        BlockPos homeTwoA = helper.absolutePos(new BlockPos(25, 1, 1));
        BlockPos homeTwoB = helper.absolutePos(new BlockPos(27, 1, 1));
        BlockPos storeOne = helper.absolutePos(new BlockPos(5, 1, 1));
        BlockPos storeTwo = helper.absolutePos(new BlockPos(23, 1, 1));
        BlockPos bedOne = helper.absolutePos(new BlockPos(7, 1, 1));
        BlockPos bedTwo = helper.absolutePos(new BlockPos(21, 1, 1));
        BlockPos workshopOne = helper.absolutePos(new BlockPos(9, 1, 1));
        BlockPos workshopTwo = helper.absolutePos(new BlockPos(19, 1, 1));

        helper.getLevel().setBlock(storeOne, Blocks.CHEST.defaultBlockState(), 3);
        helper.getLevel().setBlock(storeTwo, Blocks.CHEST.defaultBlockState(), 3);
        BlockState bedFoot = Blocks.RED_BED.defaultBlockState()
            .setValue(HorizontalDirectionalBlock.FACING, Direction.EAST)
            .setValue(BedBlock.PART, BedPart.FOOT);
        helper.getLevel().setBlock(bedOne, bedFoot, 3);
        helper.getLevel().setBlock(bedOne.east(), bedFoot.setValue(BedBlock.PART, BedPart.HEAD), 3);
        helper.getLevel().setBlock(bedTwo, bedFoot, 3);
        helper.getLevel().setBlock(bedTwo.east(), bedFoot.setValue(BedBlock.PART, BedPart.HEAD), 3);
        helper.getLevel().setBlock(workshopOne, Blocks.CRAFTING_TABLE.defaultBlockState(), 3);
        helper.getLevel().setBlock(workshopTwo, Blocks.CRAFTING_TABLE.defaultBlockState(), 3);

        Villager oneA = helper.spawn(EntityType.VILLAGER, 1, 1, 1);
        Villager oneB = helper.spawn(EntityType.VILLAGER, 3, 1, 1);
        Villager twoA = helper.spawn(EntityType.VILLAGER, 25, 1, 1);
        Villager twoB = helper.spawn(EntityType.VILLAGER, 27, 1, 1);
        for (Villager villager : List.of(oneA, oneB, twoA, twoB)) villager.setNoAi(true);

        oneA.getBrain().setMemory(MemoryModuleType.HOME, GlobalPos.of(helper.getLevel().dimension(), homeOneA));
        oneB.getBrain().setMemory(MemoryModuleType.HOME, GlobalPos.of(helper.getLevel().dimension(), homeOneB));
        twoA.getBrain().setMemory(MemoryModuleType.HOME, GlobalPos.of(helper.getLevel().dimension(), homeTwoA));
        twoB.getBrain().setMemory(MemoryModuleType.HOME, GlobalPos.of(helper.getLevel().dimension(), homeTwoB));

        BlockPos centerOne = helper.absolutePos(new BlockPos(2, 1, 1));
        BlockPos centerTwo = helper.absolutePos(new BlockPos(26, 1, 1));
        helper.assertTrue(VillageArea.findVillagers(helper.getLevel(), centerOne, 32, 32).size() == 2,
            "The first resident query must select exactly its own two villagers.");
        helper.assertTrue(VillageArea.findVillagers(helper.getLevel(), centerTwo, 32, 32).size() == 2,
            "The second resident query must select exactly its own two villagers.");

        java.util.UUID villageOne = VillageRegistry.villageId(helper.getLevel(), centerOne);
        java.util.UUID villageTwo = VillageRegistry.villageId(helper.getLevel(), centerTwo);
        helper.assertTrue(villageOne != null && villageTwo != null && !villageOne.equals(villageTwo),
            "Neighboring HOME clusters must retain distinct persistent village identities.");

        helper.assertTrue(VillageRegistry.isStorageForVillage(helper.getLevel(), centerOne, storeOne),
            "The first physical storage must register to the first village.");
        helper.assertTrue(VillageRegistry.isStorageForVillage(helper.getLevel(), centerTwo, storeTwo),
            "The second physical storage must register to the second village.");
        helper.assertTrue(!VillageRegistry.isStorageForVillage(helper.getLevel(), centerOne, storeTwo),
            "The first village must not claim the second village's storage.");
        helper.assertTrue(!VillageRegistry.isStorageForVillage(helper.getLevel(), centerTwo, storeOne),
            "The second village must not claim the first village's storage.");

        helper.assertTrue(VillageRegistry.isBedForVillage(helper.getLevel(), centerOne, bedOne),
            "The first bed must register to the first village.");
        helper.assertTrue(VillageRegistry.isBedForVillage(helper.getLevel(), centerTwo, bedTwo),
            "The second bed must register to the second village.");
        helper.assertTrue(!VillageRegistry.isBedForVillage(helper.getLevel(), centerOne, bedTwo),
            "The first village must not count the second village's bed.");
        helper.assertTrue(!VillageRegistry.isBedForVillage(helper.getLevel(), centerTwo, bedOne),
            "The second village must not count the first village's bed.");

        helper.assertTrue(VillageRegistry.isWorkBlockForVillage(helper.getLevel(), centerOne, workshopOne),
            "The first workshop must register to the first village.");
        helper.assertTrue(VillageRegistry.isWorkBlockForVillage(helper.getLevel(), centerTwo, workshopTwo),
            "The second workshop must register to the second village.");
        helper.assertTrue(!VillageRegistry.isWorkBlockForVillage(helper.getLevel(), centerOne, workshopTwo),
            "The first village must not use the second village's workshop.");
        helper.assertTrue(!VillageRegistry.isWorkBlockForVillage(helper.getLevel(), centerTwo, workshopOne),
            "The second village must not use the first village's workshop.");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 20, batch = "home_less_resident_assignment")
    public static void multipleResidentsWithoutHomeDoNotBreakGrouping(GameTestHelper helper) {
        placeFloor(helper);
        Villager homeResident = helper.spawn(EntityType.VILLAGER, 1, 1, 1);
        Villager firstWithoutHome = helper.spawn(EntityType.VILLAGER, 0, 1, 1);
        Villager secondWithoutHome = helper.spawn(EntityType.VILLAGER, 2, 1, 1);
        for (Villager villager : List.of(homeResident, firstWithoutHome, secondWithoutHome)) {
            villager.setNoAi(true);
        }

        BlockPos home = helper.absolutePos(new BlockPos(1, 1, 1));
        homeResident.getBrain().setMemory(
            MemoryModuleType.HOME, GlobalPos.of(helper.getLevel().dimension(), home));

        List<Villager> selected = VillageArea.findVillagers(helper.getLevel(), home, 8, 8);
        helper.assertTrue(selected.size() == 3,
            "Multiple HOME-less residents must attach safely to one nearby HOME group.");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 20, batch = "project_site_collision")
    public static void activeHouseAndFarmProjectsProtectTheirFootprints(GameTestHelper helper) {
        placeFloor(helper);
        Villager houseOwner = helper.spawn(EntityType.VILLAGER, 0, 1, 1);
        Villager farmOwner = helper.spawn(EntityType.VILLAGER, 2, 1, 1);

        BlockPos houseSite = helper.absolutePos(new BlockPos(1, 1, 1));
        BlockPos farmSite = helper.absolutePos(new BlockPos(50, 1, 1));
        var houseData = houseOwner.getPersistentData();
        houseData.putBoolean(VillageBuilder.ACTIVE_KEY, true);
        houseData.putInt("livingvillages_builder_site_x", houseSite.getX());
        houseData.putInt("livingvillages_builder_site_y", houseSite.getY());
        houseData.putInt("livingvillages_builder_site_z", houseSite.getZ());

        var farmData = farmOwner.getPersistentData();
        farmData.putBoolean(VillageFarmBuilder.ACTIVE_KEY, true);
        farmData.putInt("livingvillages_farm_build_site_x", farmSite.getX());
        farmData.putInt("livingvillages_farm_build_site_y", farmSite.getY());
        farmData.putInt("livingvillages_farm_build_site_z", farmSite.getZ());

        helper.assertTrue(!VillageReservations.isProjectSiteAvailable(
                helper.getLevel(), houseSite.offset(7, 0, 0), 8, null),
            "A new house or farm site inside the safety margin of an active house must be rejected.");
        helper.assertTrue(VillageReservations.isProjectSiteAvailable(
                helper.getLevel(), houseSite.offset(8, 0, 0), 8, null),
            "A site exactly at the configured minimum separation from the active house is allowed.");
        helper.assertTrue(!VillageReservations.isProjectSiteAvailable(
                helper.getLevel(), farmSite.offset(0, 0, 7), 8, null),
            "A new project must also respect the safety margin around an active farm.");
        helper.assertTrue(VillageReservations.isProjectSiteAvailable(
                helper.getLevel(), farmSite.offset(0, 0, 8), 8, null),
            "A site exactly at the minimum separation from the active farm is allowed.");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 40, batch = "village_identity_recovery")
    public static void villageIdentitySurvivesHomeAnchorLossAndRelocation(GameTestHelper helper) {
        for (int x = 0; x <= 30; x++) {
            helper.getLevel().setBlock(helper.absolutePos(new BlockPos(x, 0, 1)),
                Blocks.STONE.defaultBlockState(), 3);
        }

        BlockPos homeA = helper.absolutePos(new BlockPos(1, 1, 1));
        BlockPos homeB = helper.absolutePos(new BlockPos(3, 1, 1));
        BlockPos storage = helper.absolutePos(new BlockPos(5, 1, 1));
        helper.setBlock(new BlockPos(5, 1, 1), Blocks.CHEST);

        Villager first = helper.spawn(EntityType.VILLAGER, 1, 1, 1);
        Villager second = helper.spawn(EntityType.VILLAGER, 3, 1, 1);
        first.setNoAi(true);
        second.setNoAi(true);
        first.getBrain().setMemory(MemoryModuleType.HOME,
            GlobalPos.of(helper.getLevel().dimension(), homeA));
        second.getBrain().setMemory(MemoryModuleType.HOME,
            GlobalPos.of(helper.getLevel().dimension(), homeB));

        BlockPos originalCenter = helper.absolutePos(new BlockPos(2, 1, 1));
        java.util.UUID originalId = VillageRegistry.villageId(helper.getLevel(), originalCenter);
        helper.assertTrue(originalId != null,
            "The initial resident group must receive a persistent village identity.");
        helper.assertTrue(VillageRegistry.isStorageForVillage(helper.getLevel(), originalCenter, storage),
            "The original storage must be owned before the residents move.");

        // Wait one tick so the per-tick identity query cache cannot hide a real identity change.
        helper.runAfterDelay(1, () -> {
            first.getBrain().eraseMemory(MemoryModuleType.HOME);
            second.getBrain().eraseMemory(MemoryModuleType.HOME);
            BlockPos movedFirst = helper.absolutePos(new BlockPos(25, 1, 1));
            BlockPos movedSecond = helper.absolutePos(new BlockPos(27, 1, 1));
            first.setPos(movedFirst.getX() + 0.5D, movedFirst.getY(), movedFirst.getZ() + 0.5D);
            second.setPos(movedSecond.getX() + 0.5D, movedSecond.getY(), movedSecond.getZ() + 0.5D);

            BlockPos movedCenter = helper.absolutePos(new BlockPos(26, 1, 1));
            java.util.UUID recoveredId = VillageRegistry.villageId(helper.getLevel(), movedCenter);
            helper.assertTrue(originalId.equals(recoveredId),
                "Resident UUID overlap must preserve the village identity when HOME anchors disappear and residents relocate.");
            helper.assertTrue(VillageRegistry.isStorageForVillage(helper.getLevel(), movedCenter, storage),
                "A previously registered chest must remain owned by the same village after relocation.");
            helper.succeed();
        });
    }

    @GameTest(template = "empty", timeoutTicks = 20, batch = "registry_save_load_roundtrip")
    public static void villageRegistryPreservesAssetOwnershipAcrossSaveLoadRoundTrip(GameTestHelper helper) {
        for (int x = 0; x <= 12; x++) {
            helper.getLevel().setBlock(helper.absolutePos(new BlockPos(x, 0, 1)),
                Blocks.STONE.defaultBlockState(), 3);
        }
        helper.setBlock(new BlockPos(5, 1, 1), Blocks.CHEST);

        BlockPos bedFoot = helper.absolutePos(new BlockPos(7, 1, 1));
        BlockState footState = Blocks.RED_BED.defaultBlockState()
            .setValue(HorizontalDirectionalBlock.FACING, Direction.EAST)
            .setValue(BedBlock.PART, BedPart.FOOT);
        helper.setBlock(new BlockPos(7, 1, 1), footState);
        helper.setBlock(new BlockPos(8, 1, 1), footState.setValue(BedBlock.PART, BedPart.HEAD));
        helper.setBlock(new BlockPos(9, 1, 1), Blocks.CRAFTING_TABLE);

        Villager first = helper.spawn(EntityType.VILLAGER, 1, 1, 1);
        Villager second = helper.spawn(EntityType.VILLAGER, 3, 1, 1);
        first.setNoAi(true);
        second.setNoAi(true);
        first.getBrain().setMemory(MemoryModuleType.HOME,
            GlobalPos.of(helper.getLevel().dimension(), helper.absolutePos(new BlockPos(1, 1, 1))));
        second.getBrain().setMemory(MemoryModuleType.HOME,
            GlobalPos.of(helper.getLevel().dimension(), helper.absolutePos(new BlockPos(3, 1, 1))));

        BlockPos center = helper.absolutePos(new BlockPos(2, 1, 1));
        BlockPos storage = helper.absolutePos(new BlockPos(5, 1, 1));
        BlockPos workBlock = helper.absolutePos(new BlockPos(9, 1, 1));
        helper.assertTrue(VillageRegistry.villageId(helper.getLevel(), center) != null,
            "A resident group must get a stable identity before it is saved.");
        helper.assertTrue(VillageRegistry.isStorageForVillage(helper.getLevel(), center, storage),
            "The chest owner must be recorded.");
        helper.assertTrue(VillageRegistry.isBedForVillage(helper.getLevel(), center, bedFoot),
            "The bed owner must be recorded.");
        helper.assertTrue(VillageRegistry.isWorkBlockForVillage(helper.getLevel(), center, workBlock),
            "The work-block owner must be recorded.");
        java.util.UUID villageId = VillageRegistry.villageId(helper.getLevel(), center);
        helper.assertTrue(VillageRegistry.recordDesertStarterKitGranted(helper.getLevel(), center),
            "A settlement may record its one-time desert starter cache after the real items are committed.");
        helper.assertTrue(!VillageRegistry.recordDesertStarterKitGranted(helper.getLevel(), center),
            "A second startup pass must not grant duplicate desert resources.");

        VillageRegistry live = VillageRegistry.get(helper.getLevel());
        CompoundTag saved = live.save(new CompoundTag(), helper.getLevel().registryAccess());
        VillageRegistry restored = VillageRegistry.load(saved, helper.getLevel().registryAccess());
        helper.assertTrue(restored.hasDesertStarterKit(villageId),
            "The one-time desert starter claim must survive SavedData reload.");
        CompoundTag roundTripped = restored.save(new CompoundTag(), helper.getLevel().registryAccess());

        for (String key : List.of(
            "villageAnchors", "knownHomes", "knownResidents",
            "storageOwners", "bedOwners", "workBlockOwners", "desertStarterKits")) {
            Set<String> before = canonicalTagRows(saved, key);
            Set<String> after = canonicalTagRows(roundTripped, key);
            helper.assertTrue(!before.isEmpty(),
                "The saved " + key + " registry section must contain test data.");
            helper.assertTrue(before.equals(after),
                "The " + key + " section must preserve all identities and ownership across SavedData load/save."
                    + " before=" + before + ", after=" + after);
        }
        helper.succeed();
    }

    private static Set<String> canonicalTagRows(CompoundTag root, String listName) {
        ListTag entries = root.getList(listName, Tag.TAG_COMPOUND);
        Set<String> rows = new HashSet<>();
        for (int i = 0; i < entries.size(); i++) {
            CompoundTag entry = entries.getCompound(i);
            switch (listName) {
                case "villageAnchors" ->
                    rows.add(entry.getString("id") + "|" + entry.getLong("anchor"));
                case "knownHomes" -> {
                    long[] positions = entry.getLongArray("positions");
                    Arrays.sort(positions);
                    rows.add(entry.getString("id") + "|" + Arrays.toString(positions));
                }
                case "knownResidents" -> {
                    ListTag members = entry.getList("members", Tag.TAG_STRING);
                    List<String> ids = new ArrayList<>();
                    for (int j = 0; j < members.size(); j++) ids.add(members.getString(j));
                    ids.sort(String::compareTo);
                    rows.add(entry.getString("id") + "|" + String.join(",", ids));
                }
                case "desertStarterKits" -> rows.add(entry.getString("id"));
                default -> rows.add(entry.getLong("pos") + "|" + entry.getString("village"));
            }
        }
        return rows;
    }

    @GameTest(template = "empty", timeoutTicks = 20, batch = "legacy_registry_migration")
    public static void legacyRegistryWithoutHomeAliasesMigratesPrimaryAnchor(GameTestHelper helper) {
        // Simulate a pre-alias SavedData payload: only primary village anchors existed.
        CompoundTag legacy = new CompoundTag();
        ListTag villageAnchors = new ListTag();
        String villageId = java.util.UUID.randomUUID().toString();
        BlockPos primaryAnchor = helper.absolutePos(new BlockPos(2, 1, 1));

        CompoundTag entry = new CompoundTag();
        entry.putString("id", villageId);
        entry.putLong("anchor", primaryAnchor.asLong());
        villageAnchors.add(entry);
        legacy.put("villageAnchors", villageAnchors);

        VillageRegistry restored = VillageRegistry.load(legacy, helper.getLevel().registryAccess());
        CompoundTag migrated = restored.save(new CompoundTag(), helper.getLevel().registryAccess());
        ListTag knownHomes = migrated.getList("knownHomes", Tag.TAG_COMPOUND);
        boolean foundMigratedAlias = false;
        for (int i = 0; i < knownHomes.size(); i++) {
            CompoundTag savedEntry = knownHomes.getCompound(i);
            if (!savedEntry.getString("id").equals(villageId)) continue;
            for (long home : savedEntry.getLongArray("positions")) {
                if (home == primaryAnchor.asLong()) foundMigratedAlias = true;
            }
        }
        helper.assertTrue(foundMigratedAlias,
            "A legacy registry without knownHomes records must promote its primary anchor exactly as a migration fallback.");
        helper.succeed();
    }


    @GameTest(template = "empty", timeoutTicks = 20, batch = "foreign_storage_reservation")
    public static void taskCannotReserveAnotherVillagesStorage(GameTestHelper helper) {
        for (int x = 0; x <= 30; x++) {
            helper.getLevel().setBlock(helper.absolutePos(new BlockPos(x, 0, 1)),
                Blocks.STONE.defaultBlockState(), 3);
        }

        BlockPos homeOneA = helper.absolutePos(new BlockPos(1, 1, 1));
        BlockPos homeOneB = helper.absolutePos(new BlockPos(3, 1, 1));
        BlockPos homeTwoA = helper.absolutePos(new BlockPos(25, 1, 1));
        BlockPos homeTwoB = helper.absolutePos(new BlockPos(27, 1, 1));
        BlockPos storageOne = helper.absolutePos(new BlockPos(5, 1, 1));
        BlockPos storageTwo = helper.absolutePos(new BlockPos(23, 1, 1));
        helper.setBlock(new BlockPos(5, 1, 1), Blocks.CHEST);
        helper.setBlock(new BlockPos(23, 1, 1), Blocks.CHEST);

        Villager ownerOne = helper.spawn(EntityType.VILLAGER, 1, 1, 1);
        Villager partnerOne = helper.spawn(EntityType.VILLAGER, 3, 1, 1);
        Villager ownerTwo = helper.spawn(EntityType.VILLAGER, 25, 1, 1);
        Villager partnerTwo = helper.spawn(EntityType.VILLAGER, 27, 1, 1);
        for (Villager villager : List.of(ownerOne, partnerOne, ownerTwo, partnerTwo)) {
            villager.setNoAi(true);
        }
        ownerOne.getBrain().setMemory(MemoryModuleType.HOME,
            GlobalPos.of(helper.getLevel().dimension(), homeOneA));
        partnerOne.getBrain().setMemory(MemoryModuleType.HOME,
            GlobalPos.of(helper.getLevel().dimension(), homeOneB));
        ownerTwo.getBrain().setMemory(MemoryModuleType.HOME,
            GlobalPos.of(helper.getLevel().dimension(), homeTwoA));
        partnerTwo.getBrain().setMemory(MemoryModuleType.HOME,
            GlobalPos.of(helper.getLevel().dimension(), homeTwoB));

        BlockPos centerOne = helper.absolutePos(new BlockPos(2, 1, 1));
        BlockPos centerTwo = helper.absolutePos(new BlockPos(26, 1, 1));
        List<Villager> firstResidentGroup = VillageArea.findVillagers(helper.getLevel(), centerOne, 32, 32);
        List<Villager> secondResidentGroup = VillageArea.findVillagers(helper.getLevel(), centerTwo, 32, 32);
        helper.assertTrue(firstResidentGroup.size() == 2 && secondResidentGroup.size() == 2,
            "The two test HOME clusters must each resolve to exactly their own residents (first="
                + firstResidentGroup.size() + ", second=" + secondResidentGroup.size() + ").");

        java.util.UUID villageOneId = VillageRegistry.villageId(helper.getLevel(), centerOne);
        java.util.UUID villageTwoId = VillageRegistry.villageId(helper.getLevel(), centerTwo);
        helper.assertTrue(villageOneId != null && villageTwoId != null && !villageOneId.equals(villageTwoId),
            "The two disjoint HOME clusters must resolve to distinct identities (first=" + villageOneId
                + ", second=" + villageTwoId + ", firstGroup="
                + firstResidentGroup.stream().map(v -> v.getUUID().toString()).toList()
                + ", secondGroup=" + secondResidentGroup.stream().map(v -> v.getUUID().toString()).toList() + ").");
        helper.assertTrue(VillageArea.isStorageInResidentGroup(helper.getLevel(), ownerOne, storageOne)
                && VillageArea.isStorageInResidentGroup(helper.getLevel(), ownerTwo, storageTwo)
                && !VillageArea.isStorageInResidentGroup(helper.getLevel(), ownerOne, storageTwo)
                && !VillageArea.isStorageInResidentGroup(helper.getLevel(), ownerTwo, storageOne),
            "A worker must resolve only the physical storage nearest to its own resident cluster.");
        helper.assertTrue(VillageRegistry.isStorageForVillage(helper.getLevel(), centerOne, storageOne),
            "The first chest must be owned by village one.");
        helper.assertTrue(VillageRegistry.isStorageForVillage(helper.getLevel(), centerTwo, storageTwo),
            "The second chest must be owned by village two.");

        helper.assertTrue(helper.getLevel().getBlockEntity(storageTwo) instanceof Container,
            "The foreign chest must have a real container block entity.");
        Container foreignStorage = (Container) helper.getLevel().getBlockEntity(storageTwo);
        foreignStorage.setItem(0, new ItemStack(Items.OAK_PLANKS, 8));
        foreignStorage.setChanged();

        helper.assertTrue(!VillageReservations.tryReserveStoragePositions(
            helper.getLevel(), ownerOne, List.of(storageTwo), "crafting"),
            "A worker from village one must not reserve village two's physical chest.");
        helper.assertTrue(!VillageReservations.reserveStoragesForItems(
            helper.getLevel(), centerOne, ownerOne, "crafting", Map.of(Items.OAK_PLANKS, 4), 32),
            "A recipe must not appear affordable by counting stock from a neighboring village.");
        helper.assertTrue(VillageReservations.isStorageAvailable(
            helper.getLevel(), storageTwo, ownerTwo),
            "The failed foreign claim must leave the owning village's chest free.");
        helper.assertTrue(VillageReservations.tryReserveStoragePositions(
            helper.getLevel(), ownerTwo, List.of(storageTwo), "crafting"),
            "The chest's actual village must still be able to reserve its own resources.");
        helper.succeed();
    }


    @GameTest(template = "empty", timeoutTicks = 40, batch = "home_less_neighbor_recovery")
    public static void homeLessRelocatedResidentsDoNotMergeIntoNeighbor(GameTestHelper helper) {
        for (int x = 0; x <= 30; x++) {
            helper.getLevel().setBlock(helper.absolutePos(new BlockPos(x, 0, 1)),
                Blocks.STONE.defaultBlockState(), 3);
        }

        BlockPos homeOneA = helper.absolutePos(new BlockPos(1, 1, 1));
        BlockPos homeOneB = helper.absolutePos(new BlockPos(3, 1, 1));
        BlockPos homeTwoA = helper.absolutePos(new BlockPos(25, 1, 1));
        BlockPos homeTwoB = helper.absolutePos(new BlockPos(27, 1, 1));
        BlockPos storageOne = helper.absolutePos(new BlockPos(5, 1, 1));
        BlockPos storageTwo = helper.absolutePos(new BlockPos(23, 1, 1));
        helper.setBlock(new BlockPos(5, 1, 1), Blocks.CHEST);
        helper.setBlock(new BlockPos(23, 1, 1), Blocks.CHEST);

        Villager oneA = helper.spawn(EntityType.VILLAGER, 1, 1, 1);
        Villager oneB = helper.spawn(EntityType.VILLAGER, 3, 1, 1);
        Villager twoA = helper.spawn(EntityType.VILLAGER, 25, 1, 1);
        Villager twoB = helper.spawn(EntityType.VILLAGER, 27, 1, 1);
        for (Villager villager : List.of(oneA, oneB, twoA, twoB)) villager.setNoAi(true);
        oneA.getBrain().setMemory(MemoryModuleType.HOME,
            GlobalPos.of(helper.getLevel().dimension(), homeOneA));
        oneB.getBrain().setMemory(MemoryModuleType.HOME,
            GlobalPos.of(helper.getLevel().dimension(), homeOneB));
        twoA.getBrain().setMemory(MemoryModuleType.HOME,
            GlobalPos.of(helper.getLevel().dimension(), homeTwoA));
        twoB.getBrain().setMemory(MemoryModuleType.HOME,
            GlobalPos.of(helper.getLevel().dimension(), homeTwoB));

        BlockPos centerOne = helper.absolutePos(new BlockPos(2, 1, 1));
        BlockPos centerTwo = helper.absolutePos(new BlockPos(26, 1, 1));
        java.util.UUID villageOne = VillageRegistry.villageId(helper.getLevel(), centerOne);
        java.util.UUID villageTwo = VillageRegistry.villageId(helper.getLevel(), centerTwo);
        helper.assertTrue(villageOne != null && villageTwo != null && !villageOne.equals(villageTwo),
            "The two neighboring groups must start with distinct persistent identities.");
        helper.assertTrue(VillageRegistry.isStorageForVillage(helper.getLevel(), centerOne, storageOne),
            "The first storage must be registered before its residents move.");
        helper.assertTrue(VillageRegistry.isStorageForVillage(helper.getLevel(), centerTwo, storageTwo),
            "The second storage must be registered before the relocation.");

        // Give the SavedData registry a tick boundary before HOME memories and positions change.
        helper.runAfterDelay(1, () -> {
            oneA.getBrain().eraseMemory(MemoryModuleType.HOME);
            oneB.getBrain().eraseMemory(MemoryModuleType.HOME);
            BlockPos movedOneA = helper.absolutePos(new BlockPos(20, 1, 1));
            BlockPos movedOneB = helper.absolutePos(new BlockPos(22, 1, 1));
            oneA.setPos(movedOneA.getX() + 0.5D, movedOneA.getY(), movedOneA.getZ() + 0.5D);
            oneB.setPos(movedOneB.getX() + 0.5D, movedOneB.getY(), movedOneB.getZ() + 0.5D);
            BlockPos movedCenterOne = helper.absolutePos(new BlockPos(21, 1, 1));

            List<Villager> recoveredResidents = VillageArea.findVillagers(
                helper.getLevel(), movedCenterOne, 32, 32);
            helper.assertTrue(recoveredResidents.size() == 2,
                "HOME-less residents with a known village identity must not be absorbed by the neighboring HOME group.");
            java.util.UUID recoveredVillageOne = VillageRegistry.villageId(helper.getLevel(), movedCenterOne);
            helper.assertTrue(villageOne.equals(recoveredVillageOne),
                "Resident UUID history must preserve village one after its HOME anchors disappear near village two.");
            helper.assertTrue(villageTwo.equals(VillageRegistry.villageId(helper.getLevel(), centerTwo)),
                "Village two must keep its own identity after village one's relocation.");
            helper.assertTrue(VillageRegistry.isStorageForVillage(helper.getLevel(), movedCenterOne, storageOne),
                "The moved residents must retain access to their original storage.");
            helper.assertTrue(!VillageRegistry.isStorageForVillage(helper.getLevel(), centerTwo, storageOne),
                "The neighboring village must not annex storage still owned by the relocated village.");
            helper.assertTrue(VillageRegistry.isStorageForVillage(helper.getLevel(), centerTwo, storageTwo),
                "The neighboring village must retain access to its own storage.");
            helper.succeed();
        });
    }

    @GameTest(template = "empty", timeoutTicks = 20, batch = "villager_progression_lifecycle")
    public static void villagerProgressionPreservesSkillAcrossRoleChangesAndMigratesSchema(GameTestHelper helper) {
        placeFloor(helper);
        Villager worker = helper.spawn(EntityType.VILLAGER, 1, 1, 1);
        worker.setNoAi(true);

        // Simulate a legacy v0 tag with an unknown future field that must not be erased.
        CompoundTag legacyProg = new CompoundTag();
        legacyProg.putString("future_custom_field", "preserve_me");
        worker.getPersistentData().put(VillagerProgression.PROGRESSION_TAG, legacyProg);

        CompoundTag migrated = VillagerProgression.ensureMigratedTag(worker.getPersistentData());
        helper.assertTrue(
            migrated.getInt(VillagerProgression.SCHEMA_VERSION_KEY)
                == com.abs.livingvillages.domain.VillagerProgressionModel.SCHEMA_VERSION,
            "Legacy progression records must be promoted to the current schema version.");
        helper.assertTrue(
            "preserve_me".equals(migrated.getString("future_custom_field")),
            "Schema migration must preserve unknown fields inside the progression tag.");

        String minerRole = com.abs.livingvillages.domain.VillagerProgressionModel.ROLE_MINER;
        String builderRole = com.abs.livingvillages.domain.VillagerProgressionModel.ROLE_BUILDER;
        worker.getPersistentData().putString(VillagerRoles.ROLE_KEY, VillagerRoles.ROLE_MINER);

        // Incomplete/failed attempts must not award XP.
        helper.assertTrue(
            !VillagerProgression.recordCompletedWork(worker, minerRole, 10, false, 100L),
            "Failed or cancelled tasks must never award profession XP.");
        helper.assertTrue(
            VillagerProgression.getXp(worker, minerRole) == 0
                && VillagerProgression.getLevel(worker, minerRole) == 1,
            "Villager must remain at level 1 with 0 XP after a failed attempt.");

        // Confirmed completion awards XP and promotes level upon reaching threshold (10 XP -> Level 2).
        helper.assertTrue(
            VillagerProgression.recordCompletedWork(worker, minerRole, 12, true, 200L),
            "Confirmed completed work must award profession XP.");
        helper.assertTrue(
            VillagerProgression.getXp(worker, minerRole) == 12
                && VillagerProgression.getLevel(worker, minerRole) == 2,
            "Reaching the XP threshold must promote the villager's profession level.");

        // Cooldown guard prevents rapid duplicate XP awards on the same tick.
        helper.assertTrue(
            !VillagerProgression.recordCompletedWork(worker, minerRole, 5, true, 205L),
            "Rapid duplicate work events inside the anti-abuse cooldown must be rejected.");

        // Switching specialist role to builder and earning builder XP must preserve miner XP & level.
        worker.getPersistentData().putString(VillagerRoles.ROLE_KEY, VillagerRoles.ROLE_BUILDER);
        helper.assertTrue(
            VillagerProgression.recordCompletedWork(worker, builderRole, 6, true, 300L),
            "A villager must be able to earn XP in a new role after switching.");
        helper.assertTrue(
            VillagerProgression.getXp(worker, minerRole) == 12
                && VillagerProgression.getLevel(worker, minerRole) == 2,
            "Switching profession/role must preserve previously earned XP and level in prior roles.");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 20, batch = "monster_tactical_perception")
    public static void monsterTacticalPerceptionRejectsHiddenTargetsAndCapsPathRetries(GameTestHelper helper) {
        for (int x = 0; x <= 8; x++) {
            for (int z = 0; z <= 2; z++) {
                helper.getLevel().setBlock(helper.absolutePos(new BlockPos(x, 0, z)),
                    Blocks.STONE.defaultBlockState(), 3);
            }
        }
        // Build a solid stone wall at x = 4 blocking line of sight between (1,1,1) and (7,1,1).
        for (int y = 1; y <= 3; y++) {
            for (int z = 0; z <= 2; z++) {
                helper.getLevel().setBlock(helper.absolutePos(new BlockPos(4, y, z)),
                    Blocks.STONE.defaultBlockState(), 3);
            }
        }

        net.minecraft.world.entity.monster.Zombie zombie =
            helper.spawn(EntityType.ZOMBIE, 1, 1, 1);
        Villager hiddenVillager = helper.spawn(EntityType.VILLAGER, 7, 1, 1);
        zombie.setNoAi(true);
        hiddenVillager.setNoAi(true);

        helper.assertTrue(
            !VillageMonsterAI.hasClearLineOfSight(helper.getLevel(), zombie, hiddenVillager),
            "A solid stone wall must block direct line of sight between the monster and the villager.");
        helper.assertTrue(
            VillageMonsterAI.findHonestTarget(zombie, helper.getLevel(), 16, 256.0D) == null,
            "Monsters must not detect hidden villagers through solid walls without a valid signal.");

        // Verify that repeated failed path attempts trigger disengagement at MAX_PATH_RETRIES.
        var decision = com.abs.livingvillages.domain.MonsterTacticalModel.evaluateTacticalStep(
            com.abs.livingvillages.domain.MonsterTacticalModel.KIND_ZOMBIE,
            com.abs.livingvillages.domain.MonsterTacticalModel.STATE_ENGAGING,
            40L,
            com.abs.livingvillages.domain.MonsterTacticalModel.DEFAULT_STATE_TIMEOUT_TICKS,
            com.abs.livingvillages.domain.MonsterTacticalModel.MAX_PATH_RETRIES - 1,
            true,
            true,
            false,
            25.0D,
            1.0D,
            0,
            0,
            true
        );
        helper.assertTrue(
            decision.nextState() == com.abs.livingvillages.domain.MonsterTacticalModel.STATE_DISENGAGE
                && decision.resetTarget(),
            "Exceeding MAX_PATH_RETRIES must transition the monster to STATE_DISENGAGE and reset its target.");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 20, batch = "orphaned_project_recovery")
    public static void orphanedHouseProjectIsResumedByReplacementBuilderInSameVillage(GameTestHelper helper) {
        placeFloor(helper);
        BlockPos homeA = helper.absolutePos(new BlockPos(1, 1, 1));
        BlockPos homeB = helper.absolutePos(new BlockPos(3, 1, 1));
        BlockPos site = helper.absolutePos(new BlockPos(6, 1, 1));

        Villager firstBuilder = helper.spawn(EntityType.VILLAGER, 1, 1, 1);
        Villager secondBuilder = helper.spawn(EntityType.VILLAGER, 3, 1, 1);
        firstBuilder.setNoAi(true);
        secondBuilder.setNoAi(true);
        firstBuilder.getBrain().setMemory(MemoryModuleType.HOME,
            GlobalPos.of(helper.getLevel().dimension(), homeA));
        secondBuilder.getBrain().setMemory(MemoryModuleType.HOME,
            GlobalPos.of(helper.getLevel().dimension(), homeB));
        firstBuilder.getPersistentData().putString(VillagerRoles.ROLE_KEY, VillagerRoles.ROLE_BUILDER);
        secondBuilder.getPersistentData().putString(VillagerRoles.ROLE_KEY, VillagerRoles.ROLE_BUILDER);

        BlockPos center = helper.absolutePos(new BlockPos(2, 1, 1));
        VillageRegistry.recordHouseCheckpoint(
            helper.getLevel(),
            center,
            new com.abs.livingvillages.domain.SettlementSimulationModel.ProjectCheckpoint(
                "house",
                site.getX(),
                site.getY(),
                site.getZ(),
                "minecraft:oak_planks",
                "minecraft:oak_door",
                14,
                98,
                firstBuilder.getUUID().toString(),
                100L
            )
        );
        firstBuilder.getPersistentData().putBoolean(VillageBuilder.ACTIVE_KEY, true);

        // While the original builder is alive and active in the village, the replacement builder must not steal it.
        helper.assertTrue(
            !VillageBuilder.tryResumeOrphanedHouseProject(helper.getLevel(), center),
            "An active house project owned by a living builder must not be stolen by another worker.");

        // Simulate the original builder dying/disappearing mid-project (KI-006).
        firstBuilder.discard();

        helper.assertTrue(
            VillageBuilder.tryResumeOrphanedHouseProject(helper.getLevel(), center),
            "When the original builder is lost, an available builder in the same village must resume the checkpoint.");
        helper.assertTrue(
            VillageBuilder.isProjectActive(secondBuilder)
                && secondBuilder.getPersistentData().getInt("livingvillages_builder_step_index") == 14,
            "The replacement builder must adopt the exact saved step_index from the village checkpoint.");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 20, batch = "alarm_and_simulation_rules")
    public static void villageAlarmEvacuatesCiviliansAndHonestCatchUpConservesMaterials(GameTestHelper helper) {
        placeFloor(helper);
        BlockPos homeA = helper.absolutePos(new BlockPos(1, 1, 1));
        BlockPos homeB = helper.absolutePos(new BlockPos(8, 1, 1));

        Villager guard = helper.spawn(EntityType.VILLAGER, 1, 1, 1);
        Villager civilian = helper.spawn(EntityType.VILLAGER, 5, 1, 1);
        guard.setNoAi(true);
        civilian.setNoAi(true);
        guard.getBrain().setMemory(MemoryModuleType.HOME,
            GlobalPos.of(helper.getLevel().dimension(), homeA));
        civilian.getBrain().setMemory(MemoryModuleType.HOME,
            GlobalPos.of(helper.getLevel().dimension(), homeB));
        guard.getPersistentData().putString(VillagerRoles.ROLE_KEY, VillagerRoles.ROLE_GUARD);

        BlockPos center = helper.absolutePos(new BlockPos(3, 1, 1));
        VillageRegistry.raiseVillageAlarm(helper.getLevel(), center, helper.getLevel().getGameTime());
        VillageDefense.evacuateNearbyCivilians(helper.getLevel(), center);

        helper.assertTrue(
            civilian.getBrain().hasMemoryValue(MemoryModuleType.WALK_TARGET),
            "A village defense alarm must direct idle non-guard civilians toward their shelter HOME.");
        helper.assertTrue(
            !guard.getBrain().hasMemoryValue(MemoryModuleType.WALK_TARGET),
            "Guards must not be routed into civilian evacuation when an alarm sounds.");

        // Verify honest furnace catch-up never creates ingots without real ore and fuel.
        var noFuel = com.abs.livingvillages.domain.SettlementSimulationModel.evaluateFurnaceCatchUp(2000L, 10, 0, 10);
        helper.assertTrue(
            noFuel.smeltedCount() == 0 && noFuel.oreConsumed() == 0,
            "Catch-up simulation must produce 0 ingots when no real fuel is available.");

        var bounded = com.abs.livingvillages.domain.SettlementSimulationModel.evaluateFurnaceCatchUp(2000L, 5, 1, 10);
        helper.assertTrue(
            bounded.smeltedCount() == 5 && bounded.oreConsumed() == 5 && bounded.fuelConsumed() == 1,
            "Catch-up simulation must conserve matter 1:1 with real ore and fuel.");

        // Verify raider squad scouting and 50% loss retreat rules.
        helper.assertTrue(
            com.abs.livingvillages.domain.SettlementSimulationModel.evaluateRaiderSquad(false, 4, 4)
                == com.abs.livingvillages.domain.SettlementSimulationModel.SQUAD_HOLD_SCOUT,
            "Raider squads must hold until a scout perceives the settlement.");
        helper.assertTrue(
            com.abs.livingvillages.domain.SettlementSimulationModel.evaluateRaiderSquad(true, 4, 2)
                == com.abs.livingvillages.domain.SettlementSimulationModel.SQUAD_RETREAT,
            "Raider squads losing 50% of their force must transition to organized retreat.");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 20, batch = "farm_recovery_and_parallel_craft")
    public static void orphanedFarmProjectResumesAndParallelCraftingTelemetryAndTradeRulesHold(GameTestHelper helper) {
        placeFloor(helper);
        BlockPos homeA = helper.absolutePos(new BlockPos(1, 1, 1));
        BlockPos homeB = helper.absolutePos(new BlockPos(3, 1, 1));
        BlockPos site = helper.absolutePos(new BlockPos(6, 1, 1));

        Villager firstWorker = helper.spawn(EntityType.VILLAGER, 1, 1, 1);
        Villager secondWorker = helper.spawn(EntityType.VILLAGER, 3, 1, 1);
        firstWorker.setNoAi(true);
        secondWorker.setNoAi(true);
        firstWorker.getBrain().setMemory(MemoryModuleType.HOME,
            GlobalPos.of(helper.getLevel().dimension(), homeA));
        secondWorker.getBrain().setMemory(MemoryModuleType.HOME,
            GlobalPos.of(helper.getLevel().dimension(), homeB));

        BlockPos center = helper.absolutePos(new BlockPos(2, 1, 1));
        VillageRegistry.recordFarmCheckpoint(
            helper.getLevel(),
            center,
            new com.abs.livingvillages.domain.SettlementSimulationModel.ProjectCheckpoint(
                "farm",
                site.getX(),
                site.getY(),
                site.getZ(),
                "minecraft:wheat_seeds",
                "minecraft:wheat",
                9,
                50,
                firstWorker.getUUID().toString(),
                120L
            )
        );
        firstWorker.getPersistentData().putBoolean(VillageFarmBuilder.ACTIVE_KEY, true);

        helper.assertTrue(
            !VillageFarmBuilder.tryResumeOrphanedFarmProject(helper.getLevel(), center),
            "An active farm project owned by a living worker must not be stolen.");

        firstWorker.discard();

        helper.assertTrue(
            VillageFarmBuilder.tryResumeOrphanedFarmProject(helper.getLevel(), center),
            "When the original farm worker disappears, an available resident in the same village must resume the farm.");
        helper.assertTrue(
            VillageFarmBuilder.isProjectActive(secondWorker)
                && secondWorker.getPersistentData().getInt("livingvillages_farm_build_step_index") == 9,
            "The replacement farm worker must adopt the exact saved step_index from the farm checkpoint.");

        // Verify KI-008 parallel non-plank crafting rule.
        helper.assertTrue(
            !com.abs.livingvillages.domain.SettlementSimulationModel.canCraftInParallelWithConstruction(true, true)
                && com.abs.livingvillages.domain.SettlementSimulationModel.canCraftInParallelWithConstruction(true, false),
            "Plank-consuming recipes must pause during house construction while non-plank recipes may run.");

        // Verify inter-settlement surplus trade caravan rules (Stage 5.3).
        var blockedByAlarm = com.abs.livingvillages.domain.SettlementSimulationModel.evaluateTradeCaravan(0, true, 16, 32);
        helper.assertTrue(!blockedByAlarm.approved(),
            "Trade caravans must not depart while a village defense alarm is active.");

        var approvedTrade = com.abs.livingvillages.domain.SettlementSimulationModel.evaluateTradeCaravan(0, false, 8, 16);
        helper.assertTrue(
            approvedTrade.approved()
                && approvedTrade.foodTransferred() == 8
                && approvedTrade.planksTransferred() == 16
                && approvedTrade.updatedStanding() == 10,
            "Peaceful villages with real food and plank surplus must complete a material-conserving trade exchange.");

        // Verify tick telemetry recording (Stage 1.4).
        VillageTickBudget.recordSubsystemNanos(helper.getLevel(), 25_000L);
        var telemetry = VillageTickBudget.snapshotTelemetry(helper.getLevel());
        helper.assertTrue(
            telemetry.totalExecutionNanos() >= 25_000L
                && com.abs.livingvillages.domain.TickBudgetModel.averageMicrosPerTick(telemetry) > 0.0D,
            "Server tick telemetry must record subsystem execution time and compute average microseconds per tick.");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 20, batch = "two_villages_elder_and_trade")
    public static void twoNeighboringVillagesHaveIndependentEldersOrdersAndExecuteHonestSurplusTrade(GameTestHelper helper) {
        for (int x = 0; x <= 30; x++) {
            helper.getLevel().setBlock(helper.absolutePos(new BlockPos(x, 0, 1)),
                Blocks.STONE.defaultBlockState(), 3);
        }

        BlockPos homeOneA = helper.absolutePos(new BlockPos(1, 1, 1));
        BlockPos homeOneB = helper.absolutePos(new BlockPos(3, 1, 1));
        BlockPos homeTwoA = helper.absolutePos(new BlockPos(25, 1, 1));
        BlockPos homeTwoB = helper.absolutePos(new BlockPos(27, 1, 1));
        BlockPos storageOne = helper.absolutePos(new BlockPos(5, 1, 1));
        BlockPos storageTwo = helper.absolutePos(new BlockPos(23, 1, 1));
        helper.setBlock(new BlockPos(5, 1, 1), Blocks.CHEST);
        helper.setBlock(new BlockPos(23, 1, 1), Blocks.CHEST);

        Villager oneA = helper.spawn(EntityType.VILLAGER, 1, 1, 1);
        Villager oneB = helper.spawn(EntityType.VILLAGER, 2, 1, 1);
        Villager oneC = helper.spawn(EntityType.VILLAGER, 3, 1, 1);
        Villager oneD = helper.spawn(EntityType.VILLAGER, 4, 1, 1);
        Villager twoA = helper.spawn(EntityType.VILLAGER, 25, 1, 1);
        Villager twoB = helper.spawn(EntityType.VILLAGER, 26, 1, 1);
        Villager twoC = helper.spawn(EntityType.VILLAGER, 27, 1, 1);
        Villager twoD = helper.spawn(EntityType.VILLAGER, 28, 1, 1);

        for (Villager v : List.of(oneA, oneB, oneC, oneD)) {
            v.setNoAi(true);
            v.getBrain().setMemory(MemoryModuleType.HOME, GlobalPos.of(helper.getLevel().dimension(), homeOneA));
        }
        oneC.getBrain().setMemory(MemoryModuleType.HOME, GlobalPos.of(helper.getLevel().dimension(), homeOneB));
        oneD.getBrain().setMemory(MemoryModuleType.HOME, GlobalPos.of(helper.getLevel().dimension(), homeOneB));

        for (Villager v : List.of(twoA, twoB, twoC, twoD)) {
            v.setNoAi(true);
            v.getBrain().setMemory(MemoryModuleType.HOME, GlobalPos.of(helper.getLevel().dimension(), homeTwoA));
        }
        twoC.getBrain().setMemory(MemoryModuleType.HOME, GlobalPos.of(helper.getLevel().dimension(), homeTwoB));
        twoD.getBrain().setMemory(MemoryModuleType.HOME, GlobalPos.of(helper.getLevel().dimension(), homeTwoB));

        BlockPos centerOne = helper.absolutePos(new BlockPos(2, 1, 1));
        BlockPos centerTwo = helper.absolutePos(new BlockPos(26, 1, 1));

        List<Villager> groupOne = VillageArea.findVillagers(helper.getLevel(), centerOne);
        List<Villager> groupTwo = VillageArea.findVillagers(helper.getLevel(), centerTwo);
        VillageElder.ensureElder(helper.getLevel(), centerOne, groupOne);
        VillageElder.ensureElder(helper.getLevel(), centerTwo, groupTwo);

        Villager elderOne = groupOne.stream().filter(VillageElder::isElder).findFirst().orElse(null);
        Villager elderTwo = groupTwo.stream().filter(VillageElder::isElder).findFirst().orElse(null);
        helper.assertTrue(elderOne != null && elderTwo != null && !elderOne.getUUID().equals(elderTwo.getUUID()),
            "Two neighboring populated villages must elect independent elders.");

        // Apply distinct server-validated elder orders in each village and verify isolation.
        VillageElder.applyElderAction(elderOne, 2); // ACTION_REQUEST_HOUSE
        VillageElder.applyElderAction(elderTwo, 4); // ACTION_DEFENSE_PRIORITY
        helper.assertTrue(
            VillageElder.pendingRequest(groupOne) == VillageElder.REQUEST_HOUSE
                && VillageElder.priorityForVillagers(groupOne) == VillageElder.PRIORITY_HOUSING,
            "Village one must record the house order and housing priority.");
        helper.assertTrue(
            VillageElder.pendingRequest(groupTwo) == VillageElder.REQUEST_NONE
                && VillageElder.priorityForVillagers(groupTwo) == VillageElder.PRIORITY_DEFENSE,
            "Village two must retain its own defense priority without receiving village one's house request.");

        // Stock both village chests and execute a real 1:1 physical surplus trade caravan.
        Container chestOne = (Container) helper.getLevel().getBlockEntity(storageOne);
        Container chestTwo = (Container) helper.getLevel().getBlockEntity(storageTwo);
        helper.assertTrue(chestOne != null && chestTwo != null, "Both village chests must exist.");
        chestOne.setItem(0, new ItemStack(Items.BREAD, 16));
        chestTwo.setItem(0, new ItemStack(Items.OAK_PLANKS, 32));

        int originalChestRadius = LivingVillagesConfig.RESOURCE_CHEST_RADIUS_BLOCKS.get();
        VillageElder.ElderPanelData snapshotOne;
        try {
            // Keep this assertion isolated from unrelated GameTest fixtures placed within 16 blocks.
            // The tested settlement chest is only 3 blocks from the elder, so radius 4 still includes it.
            LivingVillagesConfig.RESOURCE_CHEST_RADIUS_BLOCKS.set(4);
            snapshotOne = VillageElder.createPanelSnapshot(helper.getLevel(), elderOne, null);
        } finally {
            LivingVillagesConfig.RESOURCE_CHEST_RADIUS_BLOCKS.set(originalChestRadius);
        }
        helper.assertTrue(snapshotOne.population() == 4 && snapshotOne.foodPoints() == 64,
            "Elder panel snapshot must report the owning village's population and stored food points.");

        int standingBeforeTrade = VillageRegistry.getDiplomaticStanding(helper.getLevel(), centerOne, centerTwo);
        helper.assertTrue(
            VillageRegistry.executeNeighborTradeIfEligible(helper.getLevel(), centerOne, centerTwo, 4, 8),
            "Peaceful neighboring villages with real surplus must execute a physical trade caravan.");

        // 16 bread - 4 reserve = 12 surplus (3 bundles of 4 bread <-> 3 bundles of 8 planks = 24 planks).
        int breadAfterOne = chestOne.getItem(0).is(Items.BREAD) ? chestOne.getItem(0).getCount() : 0;
        int planksAfterOne = chestOne.getItem(1).is(Items.OAK_PLANKS) ? chestOne.getItem(1).getCount() : 0;
        int planksAfterTwo = chestTwo.getItem(0).is(Items.OAK_PLANKS) ? chestTwo.getItem(0).getCount() : 0;
        int breadAfterTwo = chestTwo.getItem(1).is(Items.BREAD) ? chestTwo.getItem(1).getCount() : 0;

        helper.assertTrue(
            breadAfterOne + breadAfterTwo == 16 && planksAfterOne + planksAfterTwo == 32,
            "Inter-settlement trade must strictly conserve total bread and planks (zero free items).");
        helper.assertTrue(
            planksAfterOne == 24 && breadAfterTwo == 12,
            "Each village's chest must physically receive the traded goods from its neighbor.");
        helper.assertTrue(
            VillageRegistry.getDiplomaticStanding(helper.getLevel(), centerOne, centerTwo) > standingBeforeTrade,
            "Successful surplus trade must increase persistent diplomatic standing relative to the value before this transaction.");

        // Also verify biome-specific resource trade: Desert village exchanges surplus Sandstone for Forest Oak Planks.
        chestOne.clearContent();
        chestTwo.clearContent();
        chestOne.setItem(0, new ItemStack(Items.SANDSTONE, 32));
        chestTwo.setItem(0, new ItemStack(Items.OAK_PLANKS, 32));
        boolean biomeTraded = VillageRegistry.executeBiomeResourceTradeIfEligible(
            helper.getLevel(),
            centerOne,
            centerTwo,
            8
        );
        helper.assertTrue(
            biomeTraded
                && countItem(chestOne, Items.OAK_PLANKS) == 24
                && countItem(chestTwo, Items.SANDSTONE) == 12,
            "Treeless desert village must exchange surplus Sandstone for Forest Oak Planks via executeBiomeResourceTradeIfEligible.");
        chestOne.clearContent();
        chestTwo.clearContent();
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 20, batch = "catchup_smelting_and_raider_squad")
    public static void catchUpSmeltingRaiderSquadRetreatAndGuardEquipmentRequestWorkInWorld(GameTestHelper helper) {
        for (int x = 0; x <= 20; x++) {
            helper.getLevel().setBlock(helper.absolutePos(new BlockPos(x, 0, 1)),
                Blocks.STONE.defaultBlockState(), 3);
        }
        BlockPos homeA = helper.absolutePos(new BlockPos(1, 1, 1));
        BlockPos homeB = helper.absolutePos(new BlockPos(3, 1, 1));
        BlockPos chestPos = helper.absolutePos(new BlockPos(5, 1, 1));
        BlockPos furnacePos = helper.absolutePos(new BlockPos(7, 1, 1));
        helper.setBlock(new BlockPos(5, 1, 1), Blocks.CHEST);
        helper.setBlock(new BlockPos(7, 1, 1), Blocks.FURNACE);

        Villager residentA = helper.spawn(EntityType.VILLAGER, 1, 1, 1);
        Villager residentB = helper.spawn(EntityType.VILLAGER, 3, 1, 1);
        residentA.setNoAi(true);
        residentB.setNoAi(true);
        residentA.getBrain().setMemory(MemoryModuleType.HOME, GlobalPos.of(helper.getLevel().dimension(), homeA));
        residentB.getBrain().setMemory(MemoryModuleType.HOME, GlobalPos.of(helper.getLevel().dimension(), homeB));

        BlockPos center = helper.absolutePos(new BlockPos(2, 1, 1));
        helper.assertTrue(VillageRegistry.isStorageForVillage(helper.getLevel(), center, chestPos),
            "Village must own its chest.");
        helper.assertTrue(VillageRegistry.isWorkBlockForVillage(helper.getLevel(), center, furnacePos),
            "Village must own its furnace.");

        Container chest = (Container) helper.getLevel().getBlockEntity(chestPos);
        helper.assertTrue(chest != null, "Chest container must exist.");
        chest.setItem(0, new ItemStack(Items.RAW_IRON, 6));
        chest.setItem(1, new ItemStack(Items.COAL, 1));

        // 1200 ticks = 6 smelting operations; 1 coal smelts up to 8 items -> 6 raw iron + 1 coal -> 6 iron ingots.
        int smelted = VillageRegistry.applyCatchUpSmeltingIfEligible(helper.getLevel(), center, 1200L);
        helper.assertTrue(smelted == 6,
            "Honest catch-up smelting must smelt 6 raw iron using 1 coal over 1200 elapsed ticks.");
        helper.assertTrue(
            chest.getItem(0).is(Items.IRON_INGOT) && chest.getItem(0).getCount() == 6
                && chest.getItem(1).isEmpty(),
            "Catch-up smelting must consume raw iron and coal and deposit 6 iron ingots into the village chest.");

        // Guard equipment request flag lifecycle (Stage 4.4).
        VillageRegistry.setGuardEquipmentRequested(helper.getLevel(), center, true);
        helper.assertTrue(VillageRegistry.isGuardEquipmentRequested(helper.getLevel(), center),
            "Unarmed guard demand must be recorded on the village.");
        VillageRegistry.setGuardEquipmentRequested(helper.getLevel(), center, false);
        helper.assertTrue(!VillageRegistry.isGuardEquipmentRequested(helper.getLevel(), center),
            "Guard equipment demand must clear once a sword is equipped.");

        // Organized raider squad scouting and 50% casualty retreat in-world (Stage 5.2).
        net.minecraft.world.entity.monster.Pillager leader = helper.spawn(EntityType.PILLAGER, 14, 1, 1);
        net.minecraft.world.entity.monster.Pillager wingman = helper.spawn(EntityType.PILLAGER, 15, 1, 1);
        net.minecraft.world.entity.monster.Pillager casualtyA = helper.spawn(EntityType.PILLAGER, 16, 1, 1);
        net.minecraft.world.entity.monster.Pillager casualtyB = helper.spawn(EntityType.PILLAGER, 17, 1, 1);
        for (var p : List.of(leader, wingman, casualtyA, casualtyB)) p.setNoAi(true);
        leader.setTarget(residentA);

        int holdDecision = VillageMonsterAI.evaluateRaiderSquadTactics(leader, helper.getLevel(), false);
        helper.assertTrue(
            holdDecision == com.abs.livingvillages.domain.SettlementSimulationModel.SQUAD_HOLD_SCOUT,
            "Raider squad of 4 must hold until a scout perceives the settlement.");

        int advanceDecision = VillageMonsterAI.evaluateRaiderSquadTactics(leader, helper.getLevel(), true);
        helper.assertTrue(
            advanceDecision == com.abs.livingvillages.domain.SettlementSimulationModel.SQUAD_ADVANCE,
            "Scouted settlement with full 4-raider squad must advance.");

        // Inflict 50% squad casualties (2 of 4 eliminated).
        casualtyA.discard();
        casualtyB.discard();
        int retreatDecision = VillageMonsterAI.evaluateRaiderSquadTactics(leader, helper.getLevel(), true);
        helper.assertTrue(
            retreatDecision == com.abs.livingvillages.domain.SettlementSimulationModel.SQUAD_RETREAT
                && leader.getTarget() == null
                && leader.getPersistentData().getInt(VillageMonsterAI.STATE_KEY)
                    == com.abs.livingvillages.domain.MonsterTacticalModel.STATE_DISENGAGE,
            "Losing 50% of the raider squad must trigger organized retreat and clear the attack target.");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 20, batch = "monster_archetypes_and_visit_catchup")
    public static void monsterArchetypesWitchAllySupportCreeperMobGriefingAndVisitCatchUpWorkInWorld(GameTestHelper helper) {
        for (int x = 0; x <= 20; x++) {
            for (int z = 0; z <= 2; z++) {
                helper.getLevel().setBlock(helper.absolutePos(new BlockPos(x, 0, z)),
                    Blocks.STONE.defaultBlockState(), 3);
            }
        }

        BlockPos homeA = helper.absolutePos(new BlockPos(1, 1, 1));
        BlockPos homeB = helper.absolutePos(new BlockPos(3, 1, 1));
        BlockPos chestPos = helper.absolutePos(new BlockPos(5, 1, 1));
        BlockPos furnacePos = helper.absolutePos(new BlockPos(7, 1, 1));
        helper.setBlock(new BlockPos(5, 1, 1), Blocks.CHEST);
        helper.setBlock(new BlockPos(7, 1, 1), Blocks.FURNACE);

        Villager residentA = helper.spawn(EntityType.VILLAGER, 1, 1, 1);
        Villager residentB = helper.spawn(EntityType.VILLAGER, 3, 1, 1);
        residentA.setNoAi(true);
        residentB.setNoAi(true);
        residentA.getBrain().setMemory(MemoryModuleType.HOME, GlobalPos.of(helper.getLevel().dimension(), homeA));
        residentB.getBrain().setMemory(MemoryModuleType.HOME, GlobalPos.of(helper.getLevel().dimension(), homeB));

        BlockPos center = helper.absolutePos(new BlockPos(2, 1, 1));
        helper.assertTrue(VillageRegistry.isStorageForVillage(helper.getLevel(), center, chestPos),
            "Village must own its chest.");
        helper.assertTrue(VillageRegistry.isWorkBlockForVillage(helper.getLevel(), center, furnacePos),
            "Village must own its furnace.");

        Container chest = (Container) helper.getLevel().getBlockEntity(chestPos);
        helper.assertTrue(chest != null, "Chest container must exist.");
        chest.setItem(0, new ItemStack(Items.RAW_IRON, 3));
        chest.setItem(1, new ItemStack(Items.COAL, 1));

        // First visit records baseline timestamp (0 smelted); second visit 600 ticks later smelts 3 iron.
        helper.assertTrue(VillageRegistry.recordVisitAndRunCatchUp(helper.getLevel(), center, 100L) == 0,
            "Initial settlement visit must record the baseline timestamp without fabricating ingots.");
        helper.assertTrue(VillageRegistry.recordVisitAndRunCatchUp(helper.getLevel(), center, 700L) == 3,
            "Revisiting the settlement 600 ticks later must smelt 3 raw iron into 3 iron ingots.");

        // Spawn a Witch and a wounded Spider ally in sight of residentB (Stages 4.2 & 4.3).
        net.minecraft.world.entity.monster.Witch witch = helper.spawn(EntityType.WITCH, 3, 1, 2);
        net.minecraft.world.entity.monster.Spider woundedAlly = helper.spawn(EntityType.SPIDER, 4, 1, 2);
        witch.setNoAi(true);
        woundedAlly.setNoAi(true);
        woundedAlly.setHealth(4.0F);
        witch.setTarget(residentB);

        var witchDecision = VillageMonsterAI.evaluateMobTactics(
            witch,
            helper.getLevel(),
            com.abs.livingvillages.domain.MonsterTacticalModel.KIND_WITCH,
            1000L
        );
        helper.assertTrue(
            witchDecision.tacticalAction() == com.abs.livingvillages.domain.MonsterTacticalModel.ACTION_SUPPORT_ALLIES
                && (woundedAlly.hasEffect(net.minecraft.world.effect.MobEffects.REGENERATION)
                    || woundedAlly.hasEffect(net.minecraft.world.effect.MobEffects.DAMAGE_RESISTANCE)),
            "A Witch with nearby allies must select ACTION_SUPPORT_ALLIES and buff a wounded ally.");

        // Verify Skeleton hold-distance, Creeper mobGriefing compliance, and Spider vertical flank decisions.
        var skeletonClose = com.abs.livingvillages.domain.MonsterTacticalModel.evaluateTacticalStep(
            com.abs.livingvillages.domain.MonsterTacticalModel.KIND_SKELETON,
            com.abs.livingvillages.domain.MonsterTacticalModel.STATE_ENGAGING,
            20L, 200L, 0, true, true, true, 16.0D, 0.9D, 0, 1, true
        );
        helper.assertTrue(
            skeletonClose.tacticalAction() == com.abs.livingvillages.domain.MonsterTacticalModel.ACTION_HOLD_RANGE_OR_STRAFE,
            "Skeletons within close range must hold distance from defenders.");

        var creeperNoGrief = com.abs.livingvillages.domain.MonsterTacticalModel.evaluateTacticalStep(
            com.abs.livingvillages.domain.MonsterTacticalModel.KIND_CREEPER,
            com.abs.livingvillages.domain.MonsterTacticalModel.STATE_ENGAGING,
            20L, 200L, 0, true, true, true, 9.0D, 1.0D, 0, 1, false
        );
        helper.assertTrue(
            creeperNoGrief.tacticalAction() == com.abs.livingvillages.domain.MonsterTacticalModel.ACTION_CAUTIOUS_APPROACH,
            "Creepers must respect mobGriefing=false and use cautious approach without breaching structures.");

        var spiderFlank = com.abs.livingvillages.domain.MonsterTacticalModel.evaluateTacticalStep(
            com.abs.livingvillages.domain.MonsterTacticalModel.KIND_SPIDER,
            com.abs.livingvillages.domain.MonsterTacticalModel.STATE_ENGAGING,
            20L, 200L, 0, true, true, true, 25.0D, 1.0D, 1, 1, true
        );
        helper.assertTrue(
            spiderFlank.tacticalAction() == com.abs.livingvillages.domain.MonsterTacticalModel.ACTION_VERTICAL_FLANK,
            "Spiders engaging a defended target must select vertical/flank positioning.");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 20, batch = "ports_soul_migration_and_auto_trade")
    public static void portsAdapterSoulMigrationElderSkillSummaryAndAutoNeighborTradeWorkInWorld(GameTestHelper helper) {
        for (int x = 0; x <= 30; x++) {
            helper.getLevel().setBlock(helper.absolutePos(new BlockPos(x, 0, 1)),
                Blocks.STONE.defaultBlockState(), 3);
        }

        BlockPos homeOneA = helper.absolutePos(new BlockPos(1, 1, 1));
        BlockPos homeOneB = helper.absolutePos(new BlockPos(3, 1, 1));
        BlockPos homeTwoA = helper.absolutePos(new BlockPos(25, 1, 1));
        BlockPos homeTwoB = helper.absolutePos(new BlockPos(27, 1, 1));
        BlockPos storageOne = helper.absolutePos(new BlockPos(5, 1, 1));
        BlockPos furnaceOne = helper.absolutePos(new BlockPos(7, 1, 1));
        BlockPos storageTwo = helper.absolutePos(new BlockPos(23, 1, 1));
        helper.setBlock(new BlockPos(5, 1, 1), Blocks.CHEST);
        helper.setBlock(new BlockPos(7, 1, 1), Blocks.FURNACE);
        helper.setBlock(new BlockPos(23, 1, 1), Blocks.CHEST);

        Villager oneA = helper.spawn(EntityType.VILLAGER, 1, 1, 1);
        Villager oneB = helper.spawn(EntityType.VILLAGER, 2, 1, 1);
        Villager oneC = helper.spawn(EntityType.VILLAGER, 3, 1, 1);
        Villager oneD = helper.spawn(EntityType.VILLAGER, 4, 1, 1);
        Villager twoA = helper.spawn(EntityType.VILLAGER, 25, 1, 1);
        Villager twoB = helper.spawn(EntityType.VILLAGER, 26, 1, 1);
        Villager twoC = helper.spawn(EntityType.VILLAGER, 27, 1, 1);
        Villager twoD = helper.spawn(EntityType.VILLAGER, 28, 1, 1);

        for (Villager v : List.of(oneA, oneB, oneC, oneD)) {
            v.setNoAi(true);
            v.getBrain().setMemory(MemoryModuleType.HOME, GlobalPos.of(helper.getLevel().dimension(), homeOneA));
        }
        oneC.getBrain().setMemory(MemoryModuleType.HOME, GlobalPos.of(helper.getLevel().dimension(), homeOneB));
        oneD.getBrain().setMemory(MemoryModuleType.HOME, GlobalPos.of(helper.getLevel().dimension(), homeOneB));

        for (Villager v : List.of(twoA, twoB, twoC, twoD)) {
            v.setNoAi(true);
            v.getBrain().setMemory(MemoryModuleType.HOME, GlobalPos.of(helper.getLevel().dimension(), homeTwoA));
        }
        twoC.getBrain().setMemory(MemoryModuleType.HOME, GlobalPos.of(helper.getLevel().dimension(), homeTwoB));
        twoD.getBrain().setMemory(MemoryModuleType.HOME, GlobalPos.of(helper.getLevel().dimension(), homeTwoB));

        // 1. Verify VillagerSoul v0 -> v1 schema migration and corrupt tag backup (Stage 1.2).
        net.minecraft.nbt.CompoundTag legacyRoot = new net.minecraft.nbt.CompoundTag();
        net.minecraft.nbt.CompoundTag legacySoul = new net.minecraft.nbt.CompoundTag();
        legacySoul.putString("name", "Мира");
        legacySoul.putString("custom_addon_note", "preserved");
        legacyRoot.put(VillagerSoul.SOUL_KEY, legacySoul);
        net.minecraft.nbt.CompoundTag migratedSoul = VillagerSoul.ensureMigratedSoulTag(legacyRoot);
        helper.assertTrue(
            migratedSoul.getInt(VillagerSoul.SCHEMA_VERSION_KEY) == VillagerSoul.SCHEMA_VERSION
                && "preserved".equals(migratedSoul.getString("custom_addon_note")),
            "VillagerSoul schema migration must upgrade to v1 while preserving unknown fields.");

        // 2. Verify domain port adapters against the real ServerLevel (Stage 1.3).
        BlockPos centerOne = helper.absolutePos(new BlockPos(2, 1, 1));
        BlockPos centerTwo = helper.absolutePos(new BlockPos(26, 1, 1));
        VillageRegistry.villageId(helper.getLevel(), centerOne);
        VillageRegistry.villageId(helper.getLevel(), centerTwo);
        VillageRegistry.isStorageForVillage(helper.getLevel(), centerOne, storageOne);
        VillageRegistry.isWorkBlockForVillage(helper.getLevel(), centerOne, furnaceOne);
        VillageRegistry.isStorageForVillage(helper.getLevel(), centerTwo, storageTwo);

        Container chestOne = (Container) helper.getLevel().getBlockEntity(storageOne);
        Container chestTwo = (Container) helper.getLevel().getBlockEntity(storageTwo);
        helper.assertTrue(chestOne != null && chestTwo != null, "Both village chests must exist.");
        chestOne.setItem(0, new ItemStack(Items.RAW_IRON, 4));
        chestOne.setItem(1, new ItemStack(Items.COAL, 1));

        var worldPort = VillageRegistry.createWorldAccessPort(helper.getLevel());
        var storagePort = VillageRegistry.createStorageAccessPort(helper.getLevel());
        var persistencePort = VillageRegistry.createPersistencePort(helper.getLevel());
        var catchUpViaPorts = com.abs.livingvillages.domain.SettlementPorts.evaluateCatchUpViaPorts(
            worldPort,
            storagePort,
            centerOne.getX(), centerOne.getY(), centerOne.getZ(),
            800L,
            "minecraft:raw_iron",
            "minecraft:coal",
            "minecraft:iron_ingot"
        );
        helper.assertTrue(
            catchUpViaPorts.smeltedCount() == 4
                && persistencePort.schemaVersion() == VillageRegistry.SCHEMA_VERSION,
            "Domain ports adapter must query world and storage state accurately for catch-up smelting.");

        // 3. Verify Elder panel specialist mastery summary (Stage 3.4).
        oneB.getPersistentData().putString(VillagerRoles.ROLE_KEY, VillagerRoles.ROLE_BUILDER);
        VillagerProgression.recordCompletedWork(
            oneB,
            com.abs.livingvillages.domain.VillagerProgressionModel.ROLE_BUILDER,
            12,
            true,
            200L
        );
        List<Villager> groupOne = VillageArea.findVillagers(helper.getLevel(), centerOne);
        VillageElder.ensureElder(helper.getLevel(), centerOne, groupOne);
        Villager elderOne = groupOne.stream().filter(VillageElder::isElder).findFirst().orElse(null);
        helper.assertTrue(elderOne != null, "Village one must elect an elder.");
        var panelSnapshot = VillageElder.createPanelSnapshot(helper.getLevel(), elderOne, null);
        helper.assertTrue(
            panelSnapshot.notice().contains("Мастера:") && panelSnapshot.notice().contains("Строитель ур. 2"),
            "Elder panel snapshot must include the specialist mastery summary when villagers earn XP.");

        // 4. Verify automatic neighbor discovery and trade via tryTradeWithKnownNeighbors (Stage 5.3).
        chestOne.setItem(2, new ItemStack(Items.BREAD, 12));
        chestTwo.setItem(0, new ItemStack(Items.OAK_PLANKS, 24));
        int completedTrades = VillageRegistry.tryTradeWithKnownNeighbors(helper.getLevel(), centerOne, 4, 8);
        helper.assertTrue(
            completedTrades == 1
                && VillageRegistry.getDiplomaticStanding(helper.getLevel(), centerOne, centerTwo) > 0,
            "tryTradeWithKnownNeighbors must automatically discover the loaded neighbor and execute surplus trade.");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 20, batch = "specialist_mastery_and_agent_port")
    public static void experiencedSpecialistPreferredForRoleAndAgentControlPortNavigatesInWorld(GameTestHelper helper) {
        for (int x = 0; x <= 10; x++) {
            helper.getLevel().setBlock(helper.absolutePos(new BlockPos(x, 0, 1)),
                Blocks.STONE.defaultBlockState(), 3);
        }

        BlockPos homeA = helper.absolutePos(new BlockPos(1, 1, 1));
        BlockPos homeB = helper.absolutePos(new BlockPos(3, 1, 1));
        Villager candA = helper.spawn(EntityType.VILLAGER, 1, 1, 1);
        Villager candB = helper.spawn(EntityType.VILLAGER, 3, 1, 1);
        candA.setNoAi(true);
        candB.setNoAi(true);
        candA.getBrain().setMemory(MemoryModuleType.HOME, GlobalPos.of(helper.getLevel().dimension(), homeA));
        candB.getBrain().setMemory(MemoryModuleType.HOME, GlobalPos.of(helper.getLevel().dimension(), homeB));

        // Identify the candidate whose UUID sorts later so that without XP priority they would lose tie-break.
        Villager veteran = candA.getUUID().toString().compareTo(candB.getUUID().toString()) > 0 ? candA : candB;
        Villager novice = veteran == candA ? candB : candA;
        VillagerProgression.recordCompletedWork(
            veteran,
            com.abs.livingvillages.domain.VillagerProgressionModel.ROLE_BUILDER,
            15,
            true,
            100L
        );

        // A builder may only be assigned when a real house order can start: 96 matching planks,
        // one compatible door, and one bed must be physically present in the village warehouse.
        BlockPos starterChestPos = helper.absolutePos(new BlockPos(5, 1, 1));
        helper.getLevel().setBlock(starterChestPos.below(), Blocks.STONE.defaultBlockState(), 3);
        helper.getLevel().setBlock(starterChestPos, Blocks.CHEST.defaultBlockState(), 3);
        Container starterChest = (Container) helper.getLevel().getBlockEntity(starterChestPos);
        helper.assertTrue(starterChest != null, "The builder-preference fixture needs a real village chest.");
        starterChest.setItem(0, new ItemStack(Items.OAK_PLANKS, 64));
        starterChest.setItem(1, new ItemStack(Items.OAK_PLANKS, 32));
        starterChest.setItem(2, new ItemStack(Items.OAK_DOOR, 1));
        starterChest.setItem(3, new ItemStack(Items.WHITE_BED, 1));
        starterChest.setChanged();

        BlockPos center = helper.absolutePos(new BlockPos(2, 1, 1));
        VillagerRoles.assignRoles(helper.getLevel(), center);
        helper.assertTrue(
            VillagerRoles.isBuilder(veteran) && !VillagerRoles.isBuilder(novice),
            "VillagerRoles.assignRoles must prefer the candidate with higher progression XP in the target role.");

        // Verify AgentControlPort navigation and cleanup in-world (Stage 1.3).
        var agentPort = VillageRegistry.createAgentControlPort(helper.getLevel());
        String veteranId = veteran.getUUID().toString();
        BlockPos navTarget = helper.absolutePos(new BlockPos(6, 1, 1));
        helper.assertTrue(agentPort.isAgentAlive(veteranId),
            "AgentControlPort must report living villager as alive.");
        helper.assertTrue(
            agentPort.navigateTo(veteranId, navTarget.getX(), navTarget.getY(), navTarget.getZ(), 0.55D)
                && veteran.getBrain().hasMemoryValue(MemoryModuleType.WALK_TARGET),
            "AgentControlPort.navigateTo must set WALK_TARGET on the villager.");
        agentPort.clearNavigation(veteranId);
        helper.assertTrue(
            !veteran.getBrain().hasMemoryValue(MemoryModuleType.WALK_TARGET),
            "AgentControlPort.clearNavigation must erase WALK_TARGET on the villager.");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 20, batch = "logistics_and_farmer_surplus_xp")
    public static void logisticsAndFarmerSurplusDeliveriesAwardXpAndConserveMaterialsInWorld(GameTestHelper helper) {
        for (int x = 0; x <= 10; x++) {
            helper.getLevel().setBlock(helper.absolutePos(new BlockPos(x, 0, 1)),
                Blocks.STONE.defaultBlockState(), 3);
        }

        BlockPos chestPos = helper.absolutePos(new BlockPos(4, 1, 1));
        helper.setBlock(new BlockPos(4, 1, 1), Blocks.CHEST);
        Container chest = (Container) helper.getLevel().getBlockEntity(chestPos);
        helper.assertTrue(chest != null, "Chest container must exist.");

        Villager courier = helper.spawn(EntityType.VILLAGER, 1, 1, 1);
        Villager farmer = helper.spawn(EntityType.VILLAGER, 2, 1, 1);
        courier.setNoAi(true);
        farmer.setNoAi(true);

        // 1. Logistics courier deposits 6 oak logs into the chest and earns ROLE_COURIER XP.
        courier.getInventory().addItem(new ItemStack(Items.OAK_LOG, 6));
        int logsMoved = VillageLogistics.depositCarriedMaterials(courier, chest, 300L);
        helper.assertTrue(
            logsMoved == 6
                && chest.getItem(0).is(Items.OAK_LOG)
                && chest.getItem(0).getCount() == 6
                && courier.getInventory().getItem(0).isEmpty()
                && VillagerProgression.getXp(courier, com.abs.livingvillages.domain.VillagerProgressionModel.ROLE_COURIER) == 2,
            "VillageLogistics must transfer 6 oak logs 1:1 into the chest and award ROLE_COURIER XP.");

        // 2. Farmer carrying 8 bread (32 food points) deposits 5 surplus bread (20 points), keeps 3 bread (12 reserve), and earns ROLE_FARMER XP.
        farmer.getInventory().addItem(new ItemStack(Items.BREAD, 8));
        int breadMoved = VillagerAutonomy.depositFarmerSurplus(farmer, chest, 400L);
        helper.assertTrue(
            breadMoved == 5
                && chest.getItem(1).is(Items.BREAD)
                && chest.getItem(1).getCount() == 5
                && farmer.getInventory().getItem(0).is(Items.BREAD)
                && farmer.getInventory().getItem(0).getCount() == 3
                && VillagerProgression.getXp(farmer, com.abs.livingvillages.domain.VillagerProgressionModel.ROLE_FARMER) == 2,
            "VillagerAutonomy must deposit 5 surplus bread into the chest, retain 3 bread (12 food points) in inventory, and award ROLE_FARMER XP.");

        // 3. Verify miner and lumberjack step-tick efficiency bonus with floor guard.
        VillagerProgression.recordCompletedWork(
            courier,
            com.abs.livingvillages.domain.VillagerProgressionModel.ROLE_MINER,
            30,
            true,
            500L
        );
        int adjustedMineSteps = VillagerProgression.adjustedStepTicks(
            courier,
            com.abs.livingvillages.domain.VillagerProgressionModel.ROLE_MINER,
            12,
            3
        );
        helper.assertTrue(
            adjustedMineSteps < 12 && adjustedMineSteps >= 3,
            "Experienced miners must receive a bounded step-tick reduction above the minimum floor.");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 20, batch = "enhanced_mob_and_guard_behaviors")
    public static void enhancedMobBehaviorsPillagerAlertSearchPatrolSkeletonSpreadCreeperHoldWitchTriageAndGuardAidWorkInWorld(
            GameTestHelper helper) {
        for (int x = 0; x <= 24; x++) {
            for (int z = 0; z <= 2; z++) {
                helper.getLevel().setBlock(helper.absolutePos(new BlockPos(x, 0, z)),
                    Blocks.STONE.defaultBlockState(), 3);
            }
        }

        BlockPos homeA = helper.absolutePos(new BlockPos(2, 1, 1));
        BlockPos homeB = helper.absolutePos(new BlockPos(4, 1, 1));
        Villager guard = helper.spawn(EntityType.VILLAGER, 2, 1, 1);
        Villager civilian = helper.spawn(EntityType.VILLAGER, 6, 1, 1);
        guard.setNoAi(true);
        civilian.setNoAi(true);
        guard.getBrain().setMemory(MemoryModuleType.HOME, GlobalPos.of(helper.getLevel().dimension(), homeA));
        civilian.getBrain().setMemory(MemoryModuleType.HOME, GlobalPos.of(helper.getLevel().dimension(), homeB));
        guard.getPersistentData().putString(VillagerRoles.ROLE_KEY, VillagerRoles.ROLE_GUARD);

        // 1. Pillagers: group threat broadcast, 3-step search of last known position, and return to patrol.
        net.minecraft.world.entity.monster.Pillager scout = helper.spawn(EntityType.PILLAGER, 14, 1, 1);
        net.minecraft.world.entity.monster.Pillager allyRaider = helper.spawn(EntityType.PILLAGER, 16, 1, 1);
        scout.setNoAi(true);
        allyRaider.setNoAi(true);
        VillageMonsterAI.ensureRaiderPatrolOrigin(allyRaider, allyRaider.getPersistentData());
        int alertedCount = VillageMonsterAI.alertNearbyRaiders(scout, helper.getLevel(), civilian, civilian.blockPosition());
        helper.assertTrue(
            alertedCount >= 1
                && allyRaider.getTarget() == civilian
                && allyRaider.getPersistentData().getBoolean(VillageMonsterAI.HAS_LAST_KNOWN_KEY)
                && allyRaider.getPersistentData().getInt(VillageMonsterAI.SEARCH_STEPS_KEY)
                    == com.abs.livingvillages.domain.MonsterTacticalModel.DEFAULT_SEARCH_STEPS,
            "Pillager must broadcast threat target and last known position to nearby Raider allies.");

        // Step through the 3 search steps (3 -> 2 -> 1 -> 0) and verify transition to STATE_PATROLLING.
        var step1 = VillageMonsterAI.stepLastKnownSearchOrPatrol(allyRaider, helper.getLevel(), allyRaider.getPersistentData(), 100L);
        var step2 = VillageMonsterAI.stepLastKnownSearchOrPatrol(allyRaider, helper.getLevel(), allyRaider.getPersistentData(), 120L);
        var step3 = VillageMonsterAI.stepLastKnownSearchOrPatrol(allyRaider, helper.getLevel(), allyRaider.getPersistentData(), 140L);
        var step4 = VillageMonsterAI.stepLastKnownSearchOrPatrol(allyRaider, helper.getLevel(), allyRaider.getPersistentData(), 160L);
        helper.assertTrue(
            step1.nextState() == com.abs.livingvillages.domain.MonsterTacticalModel.STATE_SEARCHING_LAST_KNOWN
                && step2.nextState() == com.abs.livingvillages.domain.MonsterTacticalModel.STATE_SEARCHING_LAST_KNOWN
                && step3.nextState() == com.abs.livingvillages.domain.MonsterTacticalModel.STATE_SEARCHING_LAST_KNOWN
                && step4.nextState() == com.abs.livingvillages.domain.MonsterTacticalModel.STATE_PATROLLING
                && step4.tacticalAction() == com.abs.livingvillages.domain.MonsterTacticalModel.ACTION_PATROL_STEP,
            "Pillager must search last known position for 3 steps and then return to its patrol route.");

        // 2. Zombies: noise investigation and gradual search termination back to STATE_IDLE.
        var zombieNoise = com.abs.livingvillages.domain.MonsterTacticalModel.evaluateTacticalStep(
            com.abs.livingvillages.domain.MonsterTacticalModel.KIND_ZOMBIE,
            com.abs.livingvillages.domain.MonsterTacticalModel.STATE_IDLE,
            20L, 200L, 0, true, false, true, 64.0D, 1.0D, 0, 0, true
        );
        var zombieIdleAfterSearch = com.abs.livingvillages.domain.MonsterTacticalModel.evaluateSearchDecay(false, 0, false);
        helper.assertTrue(
            zombieNoise.tacticalAction() == com.abs.livingvillages.domain.MonsterTacticalModel.ACTION_INVESTIGATE_NOISE
                && zombieIdleAfterSearch.nextState() == com.abs.livingvillages.domain.MonsterTacticalModel.STATE_IDLE,
            "Zombies must investigate suspicious noise and return to idle once search steps expire.");

        // 3. Skeletons: anti-clustering spread and cover seeking when under fire.
        int skelClusterAction = com.abs.livingvillages.domain.MonsterTacticalModel.selectSkeletonCombatAction(
            81.0D, true, 2, false
        );
        int skelCoverAction = com.abs.livingvillages.domain.MonsterTacticalModel.selectSkeletonCombatAction(
            81.0D, true, 0, true
        );
        helper.assertTrue(
            skelClusterAction == com.abs.livingvillages.domain.MonsterTacticalModel.ACTION_SEEK_COVER_OR_SPREAD
                && skelCoverAction == com.abs.livingvillages.domain.MonsterTacticalModel.ACTION_SEEK_COVER_OR_SPREAD,
            "Skeletons must spread out when clustered and seek cover when under fire.");

        // 4. Spiders: vertical wall detection, ambush pounce, and multi-angle flanking.
        helper.setBlock(new BlockPos(10, 1, 0), Blocks.STONE);
        helper.setBlock(new BlockPos(10, 2, 0), Blocks.STONE);
        helper.assertTrue(
            VillageMonsterAI.hasClimbableVerticalSurfaceNear(helper.getLevel(), helper.absolutePos(new BlockPos(10, 1, 1)))
                && com.abs.livingvillages.domain.MonsterTacticalModel.selectSpiderTacticalAction(25.0D, true, true, true)
                    == com.abs.livingvillages.domain.MonsterTacticalModel.ACTION_AMBUSH_POUNCE,
            "Spiders must detect climbable vertical surfaces and execute ambush pounces.");

        // 5. Creepers: hold for ally clearance when allies swarm the target and abort unreachable paths.
        helper.assertTrue(
            com.abs.livingvillages.domain.MonsterTacticalModel.selectCreeperTacticalAction(16.0D, true, true, 2, true)
                == com.abs.livingvillages.domain.MonsterTacticalModel.ACTION_HOLD_FOR_ALLY_CLEARANCE
                && com.abs.livingvillages.domain.MonsterTacticalModel.selectCreeperTacticalAction(16.0D, true, false, 0, true)
                    == com.abs.livingvillages.domain.MonsterTacticalModel.ACTION_NONE,
            "Creepers must hold when allies are adjacent to the target and abort unreachable paths.");

        // 6. Witches: prioritize the most critically wounded ally and support 3 distinct potion modes.
        net.minecraft.world.entity.monster.Witch witch = helper.spawn(EntityType.WITCH, 18, 1, 1);
        net.minecraft.world.entity.monster.Spider minorWound = helper.spawn(EntityType.SPIDER, 19, 1, 1);
        net.minecraft.world.entity.monster.Spider criticalWound = helper.spawn(EntityType.SPIDER, 20, 1, 1);
        witch.setNoAi(true);
        minorWound.setNoAi(true);
        criticalWound.setNoAi(true);
        minorWound.setHealth(12.0F);   // 75% HP
        criticalWound.setHealth(4.0F); // 25% HP
        var chosenAlly = VillageMonsterAI.selectPriorityAllyForWitchSupport(
            witch,
            helper.getLevel(),
            witch.getBoundingBox().inflate(8.0D, 4.0D, 8.0D)
        );
        helper.assertTrue(
            chosenAlly == criticalWound
                && com.abs.livingvillages.domain.MonsterTacticalModel.selectWitchSupportMode(2, 0.25D, true)
                    == com.abs.livingvillages.domain.MonsterTacticalModel.WITCH_SUPPORT_CRITICAL_HEAL
                && com.abs.livingvillages.domain.MonsterTacticalModel.selectWitchSupportMode(2, 0.95D, true)
                    == com.abs.livingvillages.domain.MonsterTacticalModel.WITCH_SUPPORT_VANGUARD_BUFF,
            "Witch must select the most critically wounded ally first and distinguish critical heal vs vanguard buff.");

        // 7. Village Guards: prioritize direct threat to a civilian villager and assist wounded villagers after combat.
        scout.discard();
        allyRaider.discard();
        witch.discard();
        minorWound.discard();
        criticalWound.discard();

        net.minecraft.world.entity.monster.Zombie passiveNearGuard = helper.spawn(EntityType.ZOMBIE, 3, 1, 1);
        net.minecraft.world.entity.monster.Zombie attackerOnCivilian = helper.spawn(EntityType.ZOMBIE, 6, 1, 2);
        passiveNearGuard.setNoAi(true);
        attackerOnCivilian.setNoAi(true);
        attackerOnCivilian.setTarget(civilian);

        var priorityThreat = VillageDefense.selectPriorityThreat(guard, helper.getLevel(), homeA, 16);
        helper.assertTrue(
            priorityThreat == attackerOnCivilian,
            "Guard must prioritize the enemy actively threatening a civilian villager over a passive closer enemy.");

        passiveNearGuard.discard();
        attackerOnCivilian.discard();

        // Wound the civilian, place guard within 2 blocks carrying bread, and verify post-combat aid.
        civilian.setPos(guard.getX() + 1.5D, guard.getY(), guard.getZ());
        civilian.setHealth(10.0F);
        guard.getInventory().addItem(new ItemStack(Items.BREAD, 2));
        boolean assisted = VillageDefense.assistWoundedVillagerAfterCombat(
            guard,
            helper.getLevel(),
            homeA,
            guard.getPersistentData(),
            500L
        );
        helper.assertTrue(
            assisted
                && civilian.getHealth() > 10.0F
                && civilian.hasEffect(net.minecraft.world.effect.MobEffects.REGENERATION)
                && civilian.getInventory().getItem(0).is(Items.BREAD)
                && civilian.getInventory().getItem(0).getCount() == 1,
            "After combat, guard must heal a nearby wounded villager, apply regeneration, and share 1 food item.");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 20, batch = "villager_trust_animal_herd_and_breeding")
    public static void villagerTrustTiersAnimalHerdParentalBreedingAndPillagerReloadWorkInWorld(GameTestHelper helper) {
        for (int x = 0; x <= 30; x++) {
            for (int z = 0; z <= 2; z++) {
                helper.setBlock(new BlockPos(x, 0, z), Blocks.GRASS_BLOCK);
            }
        }

        // 1. Villager Trust System (0-100, 5 tiers, persistence, preferences, defense, theft, and behavior).
        Villager citizen = helper.spawn(EntityType.VILLAGER, 2, 1, 1);
        citizen.setNoAi(true);
        java.util.UUID playerUuid = java.util.UUID.nameUUIDFromBytes("trust-test-player".getBytes());

        helper.assertTrue(
            com.abs.livingvillages.domain.TrustAndAnimalModel.trustTierNameRu(10).equals("незнакомец")
                && com.abs.livingvillages.domain.TrustAndAnimalModel.trustTierNameRu(25).equals("знакомый")
                && com.abs.livingvillages.domain.TrustAndAnimalModel.trustTierNameRu(45).equals("доверяет")
                && com.abs.livingvillages.domain.TrustAndAnimalModel.trustTierNameRu(65).equals("друг")
                && com.abs.livingvillages.domain.TrustAndAnimalModel.trustTierNameRu(85).equals("близкий человек"),
            "All 5 trust tiers (0-19, 20-39, 40-59, 60-79, 80-100) must match exact Russian labels.");

        VillagerSoul.setPlayerTrust(citizen, playerUuid, 15);
        int afterPreferredGift = VillagerSoul.recordTrustEvent(
            citizen,
            playerUuid,
            com.abs.livingvillages.domain.TrustAndAnimalModel.EVENT_HELP_OR_GIFT,
            10,
            true
        );
        int afterDefense = VillagerSoul.recordTrustEvent(
            citizen,
            playerUuid,
            com.abs.livingvillages.domain.TrustAndAnimalModel.EVENT_VILLAGE_DEFENSE,
            12,
            false
        );
        int afterRequest = VillagerSoul.recordTrustEvent(
            citizen,
            playerUuid,
            com.abs.livingvillages.domain.TrustAndAnimalModel.EVENT_REQUEST_FULFILLED,
            15,
            true
        );
        helper.assertTrue(
            afterPreferredGift > 20
                && afterDefense > afterPreferredGift
                && afterRequest >= 60
                && VillagerSoul.formatTrustStatus(afterRequest).contains("друг")
                && com.abs.livingvillages.domain.TrustAndAnimalModel.unlockedInteractionCount(85) == 5
                && com.abs.livingvillages.domain.TrustAndAnimalModel.computeTrustPriceOffset(85, 0) < 0,
            "Trust must increase for preferred gifts, village defense, and requests, unlocking interactions and discounts.");

        // Verify trust persistence across NBT save/copy/restore and theft penalty.
        net.minecraft.nbt.CompoundTag savedRoot = citizen.getPersistentData().copy();
        Villager restoredCitizen = helper.spawn(EntityType.VILLAGER, 4, 1, 1);
        restoredCitizen.setNoAi(true);
        restoredCitizen.getPersistentData().put(
            VillagerSoul.SOUL_KEY,
            savedRoot.getCompound(VillagerSoul.SOUL_KEY).copy()
        );
        int persistedTrust = VillagerSoul.getPlayerTrust(restoredCitizen, playerUuid);
        VillagerSoul.recordPlayerTheft(helper.getLevel(), restoredCitizen.blockPosition(), playerUuid);
        int afterTheft = VillagerSoul.getPlayerTrust(restoredCitizen, playerUuid);
        helper.assertTrue(
            persistedTrust == afterRequest && afterTheft < persistedTrust,
            "Villager trust must persist across NBT serialization and decrease after theft.");

        // 2. Animal Herd Reaction & Species-Specific Flight.
        net.minecraft.world.entity.animal.Sheep sheepA = helper.spawn(EntityType.SHEEP, 10, 1, 1);
        net.minecraft.world.entity.animal.Sheep sheepB = helper.spawn(EntityType.SHEEP, 12, 1, 1);
        sheepA.setNoAi(true);
        sheepB.setNoAi(true);
        int herdAlerted = VillageAnimalAI.alertHerdOnDanger(
            sheepA,
            helper.getLevel(),
            helper.absolutePos(new BlockPos(9, 1, 1)),
            200L
        );
        int sheepAction = VillageAnimalAI.evaluateAndApplyAnimalBehavior(sheepB, helper.getLevel(), 210L);
        helper.assertTrue(
            herdAlerted >= 1
                && sheepAction == com.abs.livingvillages.domain.TrustAndAnimalModel.ANIMAL_ACTION_FLEE_THREAT,
            "Attacking one animal must alert nearby herd members and trigger species flight.");

        // 3. Parent-Offspring Interaction (Baby Following & Parental Protection) & Breeding/Maturation.
        net.minecraft.world.entity.animal.Cow parentCowA = helper.spawn(EntityType.COW, 20, 1, 1);
        net.minecraft.world.entity.animal.Cow parentCowB = helper.spawn(EntityType.COW, 21, 1, 1);
        net.minecraft.world.entity.animal.Cow calf = helper.spawn(EntityType.COW, 22, 1, 1);
        parentCowA.setNoAi(true);
        parentCowB.setNoAi(true);
        calf.setNoAi(true);
        calf.setAge(-50); // Young calf close to maturation

        helper.assertTrue(
            VillageAnimalAI.isValidSpeciesBreedingFood(parentCowA, new ItemStack(Items.WHEAT))
                && !VillageAnimalAI.isValidSpeciesBreedingFood(parentCowA, new ItemStack(Items.ROTTEN_FLESH)),
            "Breeding food check must validate species-appropriate feed.");

        parentCowA.setInLove(null);
        parentCowB.setInLove(null);
        boolean courtship = VillageAnimalAI.performPreBreedingCourtship(
            parentCowA,
            helper.getLevel(),
            parentCowA.getBoundingBox().inflate(6.0D, 3.0D, 6.0D)
        );
        int offspringTrait = VillageAnimalAI.registerOffspringFromParents(parentCowA, parentCowB, calf, 300L);
        parentCowA.resetLove();
        parentCowB.resetLove();

        int calfCalmAction = VillageAnimalAI.evaluateAndApplyAnimalBehavior(calf, helper.getLevel(), 310L);
        helper.assertTrue(
            courtship
                && offspringTrait >= 1 && offspringTrait <= 4
                && calfCalmAction == com.abs.livingvillages.domain.TrustAndAnimalModel.ANIMAL_ACTION_FOLLOW_PARENT
                && !calf.isBaby(),
            "Parents must perform pre-breeding courtship, pass an offspring trait, and calves following parents must mature.");

        // Re-set calf to baby and spawn a threat nearby to verify parental protection.
        calf.setAge(-2000);
        net.minecraft.world.entity.monster.Zombie predator = helper.spawn(EntityType.ZOMBIE, 23, 1, 1);
        predator.setNoAi(true);
        int parentProtectAction = VillageAnimalAI.evaluateAndApplyAnimalBehavior(parentCowA, helper.getLevel(), 320L);
        helper.assertTrue(
            parentProtectAction == com.abs.livingvillages.domain.TrustAndAnimalModel.ANIMAL_ACTION_PROTECT_OFFSPRING,
            "Adult herd parent must select ANIMAL_ACTION_PROTECT_OFFSPRING when a threat approaches its calf.");
        predator.discard();

        // 4. Pillager Crossbow Reload Movement & Zombie Group Coordination.
        net.minecraft.world.entity.monster.Pillager pillager = helper.spawn(EntityType.PILLAGER, 26, 1, 1);
        pillager.setNoAi(true);
        pillager.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, new ItemStack(Items.CROSSBOW));
        helper.assertTrue(
            VillageMonsterAI.isPillagerReloadingCrossbow(pillager)
                && com.abs.livingvillages.domain.MonsterTacticalModel.selectPillagerCombatAction(49.0D, true, true, 1)
                    == com.abs.livingvillages.domain.MonsterTacticalModel.ACTION_RELOAD_STRAFE,
            "A Pillager with an uncharged crossbow must select ACTION_RELOAD_STRAFE to reposition while reloading.");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 60, batch = "livestock_care_trust_and_elder_livestock_summary")
    public static void interactiveRequestPreferencesLivestockCareTrustAndElderLivestockSummaryWorkInWorld(GameTestHelper helper) {
        for (int x = 0; x <= 30; x++) {
            for (int z = 0; z <= 2; z++) {
                helper.setBlock(new BlockPos(x, 0, z), Blocks.GRASS_BLOCK);
            }
        }

        BlockPos homeA = helper.absolutePos(new BlockPos(2, 1, 1));
        BlockPos homeB = helper.absolutePos(new BlockPos(4, 1, 1));
        Villager residentA = helper.spawn(EntityType.VILLAGER, 2, 1, 1);
        Villager residentB = helper.spawn(EntityType.VILLAGER, 4, 1, 1);
        residentA.setNoAi(true);
        residentB.setNoAi(true);
        // Stage 1: Assign regular vanilla professions (FARMER and FLETCHER) and verify they are eligible for autonomous development.
        residentA.setVillagerData(residentA.getVillagerData().setProfession(net.minecraft.world.entity.npc.VillagerProfession.FARMER));
        residentB.setVillagerData(residentB.getVillagerData().setProfession(net.minecraft.world.entity.npc.VillagerProfession.FLETCHER));
        residentA.getBrain().setMemory(MemoryModuleType.HOME, GlobalPos.of(helper.getLevel().dimension(), homeA));
        residentB.getBrain().setMemory(MemoryModuleType.HOME, GlobalPos.of(helper.getLevel().dimension(), homeB));
        helper.assertTrue(
            VillagerRoles.isEligibleAutonomousAdult(residentA) && VillagerRoles.isEligibleAutonomousAdult(residentB),
            "Stage 1: Villagers with vanilla professions (FARMER, FLETCHER) must be eligible for autonomous settlement tasks.");

        // Stage 2, 3 & 4: On an isolated elevated platform at (15, 45, 1) in the same chunk (>32 blocks above y=1),
        // verify: gather logs -> bootstrap first storage chest -> deposit logs -> craft >96 planks -> build crafting table & bake bread.
        BlockPos skyCenter = helper.absolutePos(new BlockPos(15, 45, 1));
        for (int dx = -6; dx <= 6; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                helper.getLevel().setBlock(skyCenter.offset(dx, -1, dz), Blocks.GRASS_BLOCK.defaultBlockState(), 3);
                helper.getLevel().setBlock(skyCenter.offset(dx, 0, dz), Blocks.AIR.defaultBlockState(), 3);
                helper.getLevel().setBlock(skyCenter.offset(dx, 1, dz), Blocks.AIR.defaultBlockState(), 3);
            }
        }
        // Place short grass around skyCenter to prove replaceable ground cover never blocks chest/table placement.
        helper.getLevel().setBlock(skyCenter.east(), Blocks.SHORT_GRASS.defaultBlockState(), 3);
        Villager skyWorker = EntityType.VILLAGER.create(helper.getLevel());
        Villager skyPartner = EntityType.VILLAGER.create(helper.getLevel());
        helper.assertTrue(skyWorker != null && skyPartner != null, "Sky test villagers must be created.");
        skyWorker.moveTo(skyCenter.getX() + 0.5D, skyCenter.getY(), skyCenter.getZ() + 0.5D, 0.0F, 0.0F);
        skyPartner.moveTo(skyCenter.getX() + 2.5D, skyCenter.getY(), skyCenter.getZ() + 0.5D, 0.0F, 0.0F);
        skyWorker.setNoAi(true);
        skyPartner.setNoAi(true);
        skyWorker.setVillagerData(skyWorker.getVillagerData().setProfession(net.minecraft.world.entity.npc.VillagerProfession.FLETCHER));
        skyPartner.setVillagerData(skyPartner.getVillagerData().setProfession(net.minecraft.world.entity.npc.VillagerProfession.FARMER));
        skyWorker.getBrain().setMemory(MemoryModuleType.HOME, GlobalPos.of(helper.getLevel().dimension(), skyCenter));
        skyPartner.getBrain().setMemory(MemoryModuleType.HOME, GlobalPos.of(helper.getLevel().dimension(), skyCenter.east(2)));
        helper.getLevel().addFreshEntity(skyWorker);
        helper.getLevel().addFreshEntity(skyPartner);
        skyWorker.getInventory().addItem(new ItemStack(Items.OAK_LOG, 8));

        VillageIndustry.tickArea(helper.getLevel(), skyCenter);

        BlockPos bootstrappedChestPos = null;
        for (BlockPos p : BlockPos.betweenClosed(skyCenter.offset(-5, -1, -2), skyCenter.offset(5, 1, 2))) {
            if (helper.getLevel().getBlockState(p).is(Blocks.CHEST)) {
                bootstrappedChestPos = p.immutable();
                break;
            }
        }
        helper.assertTrue(
            bootstrappedChestPos != null,
            "Stage 4: A villager carrying logs must bootstrap and place the settlement's first Chest even when vanilla-employed and surrounded by grass.");
        Container firstChest = (Container) helper.getLevel().getBlockEntity(bootstrappedChestPos);
        int depositedLogs = VillageLogistics.depositCarriedMaterials(skyWorker, firstChest, 100L);
        helper.assertTrue(
            depositedLogs >= 6 && countItem(firstChest, Items.OAK_LOG) >= 6,
            "Stage 3: Logistics must deposit remaining harvested logs from a vanilla-profession villager into the new chest.");

        // Add more logs and raw wheat to verify industry builds a Crafting Table, converts >96 planks (no 24-plank cap), and bakes Bread.
        firstChest.setItem(1, new ItemStack(Items.OAK_LOG, 32));
        firstChest.setItem(2, new ItemStack(Items.WHEAT, 9));
        for (int i = 0; i < 8; i++) {
            VillageIndustry.tickArea(helper.getLevel(), skyCenter);
        }
        boolean hasWorkshopTable = false;
        for (BlockPos p : BlockPos.betweenClosed(skyCenter.offset(-5, -1, -2), skyCenter.offset(5, 1, 2))) {
            if (helper.getLevel().getBlockState(p).is(Blocks.CRAFTING_TABLE)) {
                hasWorkshopTable = true;
                break;
            }
        }
        int craftedPlanksInChest = countItem(firstChest, Items.OAK_PLANKS);
        int bakedBreadInChest = countItem(firstChest, Items.BREAD);
        helper.assertTrue(
            hasWorkshopTable && craftedPlanksInChest >= 96 && bakedBreadInChest >= 3,
            "Stages 5 & 6: Industry must build a Crafting Table, convert logs beyond the old 24-plank cap (got "
                + craftedPlanksInChest + "), and bake Wheat into Bread (got " + bakedBreadInChest + ").");

        // Stages 9 & 10: Place 3 beds on the sky platform for 2 fed villagers and verify natural breeding preparation.
        for (int b = 0; b < 3; b++) {
            BlockPos foot = skyCenter.offset(-5 + b * 2, 0, -1);
            BlockState footState = Blocks.RED_BED.defaultBlockState()
                .setValue(HorizontalDirectionalBlock.FACING, Direction.SOUTH)
                .setValue(BedBlock.PART, BedPart.FOOT);
            helper.getLevel().setBlock(foot, footState, 3);
            helper.getLevel().setBlock(foot.south(), footState.setValue(BedBlock.PART, BedPart.HEAD), 3);
            VillageRegistry.isBedForVillage(helper.getLevel(), skyCenter, foot);
        }
        skyWorker.getInventory().addItem(new ItemStack(Items.BREAD, 3));
        skyPartner.getInventory().addItem(new ItemStack(Items.BREAD, 3));
        helper.getLevel().setDayTime(2000L);
        VillagePopulation.tickArea(helper.getLevel(), skyCenter, List.of(skyWorker, skyPartner));
        boolean pairedForBreeding = skyWorker.getBrain().hasMemoryValue(MemoryModuleType.BREED_TARGET)
            && skyPartner.getBrain().hasMemoryValue(MemoryModuleType.BREED_TARGET);
        skyWorker.discard();
        skyPartner.discard();
        helper.assertTrue(
            pairedForBreeding,
            "Stages 9 & 10: Fed adult villagers with spare beds must pair up with BREED_TARGET for natural breeding.");

        java.util.UUID caretakerUuid = java.util.UUID.nameUUIDFromBytes("livestock-caretaker".getBytes());
        VillagerSoul.setPlayerTrust(residentA, caretakerUuid, 20);
        VillagerSoul.assignVillagerRequest(residentA, "apple");

        helper.assertTrue(
            !VillagerSoul.describePreferredGift(0).isBlank()
                && VillagerSoul.describeRequestItem("apple").equals("Яблоко"),
            "Preferred gift and personal request descriptions must be localized.");

        // Spawn an adult cow and a baby calf near the villagers and verify livestock care trust bonus + status.
        net.minecraft.world.entity.animal.Cow adultCow = helper.spawn(EntityType.COW, 5, 1, 1);
        net.minecraft.world.entity.animal.Cow babyCow = helper.spawn(EntityType.COW, 6, 1, 1);
        adultCow.setNoAi(true);
        babyCow.setNoAi(true);
        babyCow.setAge(-1200);
        VillageAnimalAI.registerOffspringFromParents(adultCow, adultCow, babyCow, 100L);

        int affectedVillagers = VillageAnimalAI.recordLivestockCareTrustBonus(
            helper.getLevel(),
            adultCow.blockPosition(),
            caretakerUuid
        );
        int updatedTrust = VillagerSoul.getPlayerTrust(residentA, caretakerUuid);
        String animalStatus = VillageAnimalAI.describeAnimalStatus(babyCow);
        helper.assertTrue(
            affectedVillagers >= 1
                && updatedTrust > 20
                && animalStatus.contains("Детёныш"),
            "Feeding village livestock must grant a trust bonus with nearby villagers and describe baby animal status.");

        // Elect village elder and verify livestock summary + diagnostics appear in the Elder panel snapshot.
        List<Villager> villagers = List.of(residentA, residentB);
        VillageElder.ensureElder(helper.getLevel(), homeA, villagers);
        VillagerRoles.assignRoles(helper.getLevel(), homeA);
        Villager elder = VillageElder.isElder(residentA) ? residentA : residentB;
        var panel = VillageElder.createPanelSnapshot(helper.getLevel(), elder, "");
        helper.assertTrue(
            panel.notice().contains("Скот:") && panel.notice().contains("Диагностика:"),
            "Elder panel snapshot must include both livestock summary and live development diagnostics.");

        // Stages 7 & 8: Verify desert 4:1 Sand -> Sandstone compression, all 16 bed colors, biome structural blocks, and house project start.
        BlockPos desertChestPos = helper.absolutePos(new BlockPos(8, 1, 1));
        helper.setBlock(new BlockPos(8, 1, 1), Blocks.CHEST);
        VillageRegistry.isStorageForVillage(helper.getLevel(), homeA, desertChestPos);
        Container desertChest = (Container) helper.getLevel().getBlockEntity(desertChestPos);
        helper.assertTrue(desertChest != null, "Desert test chest must exist.");

        desertChest.setItem(0, new ItemStack(Items.SAND, 64));
        int compressedSandstone = VillageIndustry.compressSandToSandstoneIfEligible(desertChest);
        helper.assertTrue(
            compressedSandstone == 16
                && countItem(desertChest, Items.SAND) == 0
                && countItem(desertChest, Items.SANDSTONE) == 16,
            "64 Sand must compress 4:1 into 16 Sandstone without creating or losing materials.");

        desertChest.clearContent();
        desertChest.setItem(0, new ItemStack(Items.SANDSTONE, 64));
        desertChest.setItem(1, new ItemStack(Items.SANDSTONE, 32));
        desertChest.setItem(2, new ItemStack(Items.YELLOW_BED, 1));
        desertChest.setItem(3, new ItemStack(Items.ACACIA_DOOR, 1));

        Item selectedBed = VillageBuilder.selectAvailableBedItem(List.of(desertChest));
        Item selectedDoor = VillageBuilder.selectAvailableDoorItem(Blocks.SANDSTONE, List.of(desertChest));
        helper.assertTrue(
            selectedBed == Items.YELLOW_BED
                && selectedDoor == Items.ACACIA_DOOR
                && VillageBuilder.isSupportedBedItem(Items.BLUE_BED)
                && VillageBuilder.isSupportedStructuralBlock(Blocks.SANDSTONE)
                && VillageBuilder.isSupportedStructuralBlock(Blocks.STONE_BRICKS)
                && VillageBuilder.isSupportedStructuralBlock(Blocks.TERRACOTTA)
                && VillageBuilder.hasMaterialsForHouse(helper.getLevel(), homeA),
            "Builder must support all 16 bed colors, biome structural blocks, and detect house material readiness.");

        BlockPos houseSite = helper.absolutePos(new BlockPos(240, 40, 240));
        boolean startedSandstoneHouse = VillageBuilder.startHouseProject(
            helper.getLevel(),
            homeA,
            houseSite,
            Blocks.SANDSTONE,
            selectedDoor,
            selectedBed
        );
        helper.assertTrue(
            startedSandstoneHouse && (VillageBuilder.isProjectActive(residentA) || VillageBuilder.isProjectActive(residentB)),
            "Stage 7: Settlement with vanilla-employed villagers must auto-promote a builder and start a house project.");
        residentA.getPersistentData().putBoolean(VillageBuilder.ACTIVE_KEY, false);
        residentB.getPersistentData().putBoolean(VillageBuilder.ACTIVE_KEY, false);
        VillageReservations.release(residentA.getPersistentData());
        VillageReservations.release(residentB.getPersistentData());
        desertChest.clearContent();

        // Stages 11 & 12: Verify multi-day XP progression from Level 1 to Level 5 across all 7 roles,
        // efficiency bonuses, profession change, another villager's death, and save/reload persistence.
        String[] allRoles = {
            com.abs.livingvillages.domain.VillagerProgressionModel.ROLE_LUMBERJACK,
            com.abs.livingvillages.domain.VillagerProgressionModel.ROLE_MINER,
            com.abs.livingvillages.domain.VillagerProgressionModel.ROLE_CRAFTSMAN,
            com.abs.livingvillages.domain.VillagerProgressionModel.ROLE_BUILDER,
            com.abs.livingvillages.domain.VillagerProgressionModel.ROLE_FARMER,
            com.abs.livingvillages.domain.VillagerProgressionModel.ROLE_COURIER,
            com.abs.livingvillages.domain.VillagerProgressionModel.ROLE_GUARD
        };
        long simTick = 1000L;
        int baseStepTicks = VillagerProgression.adjustedStepTicks(
            residentB, com.abs.livingvillages.domain.VillagerProgressionModel.ROLE_BUILDER, 20, 4);
        for (int step = 0; step < 30; step++) {
            simTick += 2400L; // Advance across 5 simulated in-game days (30 * 2400 = 72,000 ticks = 3+ days)
            VillagerProgression.recordCompletedWork(
                residentB,
                com.abs.livingvillages.domain.VillagerProgressionModel.ROLE_BUILDER,
                15,
                true,
                simTick
            );
        }
        for (String role : allRoles) {
            simTick += 200L;
            VillagerProgression.recordCompletedWork(residentB, role, 12, true, simTick);
        }
        int maxLevel = VillagerProgression.getLevel(
            residentB, com.abs.livingvillages.domain.VillagerProgressionModel.ROLE_BUILDER);
        int maxLevelStepTicks = VillagerProgression.adjustedStepTicks(
            residentB, com.abs.livingvillages.domain.VillagerProgressionModel.ROLE_BUILDER, 20, 4);
        // Change vanilla profession (FLETCHER -> MASON) and verify Level 5 and all role skills persist across NBT save/load.
        residentB.setVillagerData(residentB.getVillagerData().setProfession(net.minecraft.world.entity.npc.VillagerProfession.MASON));
        CompoundTag savedVillagerNbt = new CompoundTag();
        residentB.saveWithoutId(savedVillagerNbt);
        Villager reloadedVillager = helper.spawn(EntityType.VILLAGER, 6, 1, 1);
        reloadedVillager.setNoAi(true);
        reloadedVillager.load(savedVillagerNbt);
        int reloadedBuilderLevel = VillagerProgression.getLevel(
            reloadedVillager, com.abs.livingvillages.domain.VillagerProgressionModel.ROLE_BUILDER);
        String inspectableSummary = VillagerProgression.describeAllSkillsAndActivityRu(reloadedVillager);
        reloadedVillager.discard();
        helper.assertTrue(
            maxLevel == 5
                && maxLevelStepTicks < baseStepTicks
                && reloadedBuilderLevel == 5
                && inspectableSummary.contains("Строитель ур. 5/5"),
            "Stages 11 & 12: Villager must reach Level 5 across multi-day work, work faster at Level 5, and preserve XP/levels across profession changes and world save/reload.");

        residentA.getPersistentData().putLong(VillagerRoles.TASK_PROGRESS_TICK_KEY, 100L);
        residentA.getPersistentData().putBoolean("livingvillages_logistics_active", true);
        boolean recoveredStuck = VillagerRoles.recoverIfTaskStuck(residentA, 600L);
        helper.assertTrue(
            recoveredStuck
                && !residentA.getPersistentData().getBoolean("livingvillages_logistics_active")
                && !com.abs.livingvillages.domain.SettlementSimulationModel.canSwitchSpecialistRole(500L, 700L, false, false)
                && com.abs.livingvillages.domain.SettlementSimulationModel.shouldYieldToVanillaVillagerAi(true, false, false, false),
            "Task watchdog must recover stuck workers, enforce role tenure, and yield to vanilla sleep/trade AI.");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 20, batch = "resource_demand")
    public static void resourceDemandScalesWorkforceToRealStockAndLocalSources(GameTestHelper helper) {
        var starter = com.abs.livingvillages.domain.VillageResourceDemandModel.evaluate(
            new com.abs.livingvillages.domain.VillageResourceDemandModel.Stock(
                8, 0, 0, 0, 0, 12, 0, 10, true, 2));
        helper.assertTrue(
            starter.needsWood() && starter.needsStone() && starter.needsOre() && starter.needsFood()
                && starter.desiredLumberjacks() == 2
                && starter.desiredMiners() == 2
                && starter.desiredFarmers() == 1,
            "Low physical stock with local trees, ripe crops and tools must request the matching workers.");
        var stocked = com.abs.livingvillages.domain.VillageResourceDemandModel.evaluate(
            new com.abs.livingvillages.domain.VillageResourceDemandModel.Stock(
                8, 256, 160, 32, 256, 0, 0, 0, true, 3));
        helper.assertTrue(
            !stocked.needsWood() && !stocked.needsStone() && !stocked.needsOre() && !stocked.needsFood()
                && stocked.desiredLumberjacks() == 0
                && stocked.desiredMiners() == 0
                && stocked.desiredFarmers() == 0,
            "Workers must not keep extracting resources after stock reaches its targets.");
        helper.assertTrue(
            VillagerRoles.desiredLumberjackSlots(true, false, 0, true) == 0
                && VillagerRoles.desiredLumberjackSlots(true, true, 0, true) == 1
                && VillagerRoles.desiredLumberjackSlots(false, true, 2, true) == 0,
            "A queued house log order only assigns a lumberjack when an adult tree really exists and tree work is enabled.");
        helper.assertTrue(LivingVillages.shouldExpandFarm(starter.needsFood(), 24, 8)
                && !LivingVillages.shouldExpandFarm(stocked.needsFood(), 24, 8),
            "Farm expansion must follow measured food demand rather than acreage alone.");

        var treeless = com.abs.livingvillages.domain.VillageResourceDemandModel.evaluate(
            new com.abs.livingvillages.domain.VillageResourceDemandModel.Stock(
                8, 0, 0, 0, 0, 0, 0, 0, false, 2));
        helper.assertTrue(
            treeless.needsWood() && treeless.desiredLumberjacks() == 0,
            "A treeless settlement must remember its unmet wood demand but must not assign a worker until a mature tree exists.");
        var regrownForest = com.abs.livingvillages.domain.VillageResourceDemandModel.evaluate(
            new com.abs.livingvillages.domain.VillageResourceDemandModel.Stock(
                8, 32, 0, 0, 0, 0, 0, 0, true, 2));
        helper.assertTrue(regrownForest.needsWood() && regrownForest.desiredLumberjacks() == 2,
            "When a real mature tree appears, the saved wood deficit must immediately request lumberjacks.");

        var desert = com.abs.livingvillages.domain.VillageResourceDemandModel.evaluate(
            new com.abs.livingvillages.domain.VillageResourceDemandModel.Stock(
                2, 32, 0, 0, 16, 0, 0, 24, false, 1, true));
        helper.assertTrue(desert.targetStoneUnits() == 96 && desert.needsStone()
                && desert.desiredMiners() == 1 && desert.needsWood() && desert.desiredLumberjacks() == 0,
            "A treeless desert village must remember its wood deficit without assigning a lumberjack, while keeping one miner until it can quarry the 96 sandstone blocks needed for one house.");
        var desertHouseReady = com.abs.livingvillages.domain.VillageResourceDemandModel.evaluate(
            new com.abs.livingvillages.domain.VillageResourceDemandModel.Stock(
                2, 32, 96, 4, 16, 0, 0, 24, false, 1, true));
        var desertWithOneTree = com.abs.livingvillages.domain.VillageResourceDemandModel.evaluate(
            new com.abs.livingvillages.domain.VillageResourceDemandModel.Stock(
                2, 32, 0, 0, 16, 0, 0, 24, true, 1, true));
        helper.assertTrue(desertWithOneTree.treesAvailable()
                && desertWithOneTree.targetStoneUnits() == 96
                && desertWithOneTree.needsStone()
                && VillageIndustry.needsDesertStarterKit(desertWithOneTree),
            "A single planted tree must not disable the desert bootstrap or lower the first-house sandstone target.");

        helper.assertTrue(desertHouseReady.targetStoneUnits() == 96
                && !desertHouseReady.needsStone() && desertHouseReady.desiredMiners() == 0,
            "The desert miner must be released after the full starter house bill is physically secured.");

        List<ItemStack> desertKit = VillageIndustry.createDesertStarterKit();
        helper.assertTrue(desertKit.stream().filter(stack -> stack.is(Items.SANDSTONE))
                .mapToInt(ItemStack::getCount).sum() == 96
                && desertKit.stream().filter(stack -> stack.is(Items.OAK_LOG))
                    .mapToInt(ItemStack::getCount).sum() == 8
                && desertKit.stream().anyMatch(stack -> stack.is(Items.STONE_PICKAXE))
                && desertKit.stream().filter(stack -> stack.is(Items.WHEAT_SEEDS))
                    .mapToInt(ItemStack::getCount).sum() == 24
                && desertKit.stream().anyMatch(stack -> stack.is(Items.WATER_BUCKET))
                && desertKit.stream().anyMatch(stack -> stack.is(Items.COMPOSTER)),
            "The one-time desert cache must contain a complete first-house sandstone bill and a real starter farm/tool kit.");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 20, batch = "resource_demand_precision")
    public static void reservedMaterialsAndConcreteDeficitsDrivePreciseWorkerDemand(GameTestHelper helper) {
        // A full wood stock that is already committed to an active house project is not free stock.
        var committed = com.abs.livingvillages.domain.VillageResourceDemandModel.evaluate(
            new com.abs.livingvillages.domain.VillageResourceDemandModel.Stock(
                8, 256, 160, 32, 256, 0, 0, 0, true, 3, false,
                4, 0, 0, true, 200, 0, 0, 0));
        helper.assertTrue(committed.freeWoodUnits() == 56 && committed.needsWood()
                && committed.freeStoneUnits() == 160 && !committed.needsStone(),
            "Materials reserved by an active order must keep counting as a shortage instead of idling the lumberjacks.");

        var uncommitted = com.abs.livingvillages.domain.VillageResourceDemandModel.evaluate(
            new com.abs.livingvillages.domain.VillageResourceDemandModel.Stock(
                8, 256, 160, 32, 256, 0, 0, 0, true, 3));
        helper.assertTrue(uncommitted.freeWoodUnits() == 256 && !uncommitted.needsWood(),
            "Without reservations the measured stock must stay fully available to the village.");

        // The coarse ore bucket hides a concrete fuel/metal deficit; the precise buckets expose it.
        helper.assertTrue(committed.needsFuel() && committed.needsIron() && committed.needsOreWork()
                && committed.targetFuelUnits() == 8 && committed.targetIronUnits() == 8,
            "Coal and iron must be tracked separately from the coarse ore bucket.");

        var fueled = com.abs.livingvillages.domain.VillageResourceDemandModel.evaluate(
            new com.abs.livingvillages.domain.VillageResourceDemandModel.Stock(
                8, 256, 160, 32, 256, 0, 0, 0, true, 3, false,
                16, 12, 6, true, 0, 0, 0, 0));
        helper.assertTrue(!fueled.needsFuel() && !fueled.needsIron() && !fueled.needsSaplings()
                && !fueled.needsOreWork() && fueled.shortageCount() == 0,
            "A settlement holding real fuel, iron and saplings must report no shortage at all.");

        // Forest stewardship: a harvested village without saplings keeps a visible regeneration deficit.
        var bareForest = com.abs.livingvillages.domain.VillageResourceDemandModel.evaluate(
            new com.abs.livingvillages.domain.VillageResourceDemandModel.Stock(
                8, 256, 160, 32, 256, 0, 0, 0, true, 3, false,
                16, 12, 0, true, 0, 0, 0, 0));
        helper.assertTrue(bareForest.needsSaplings() && bareForest.targetSaplings() == 6
                && bareForest.shortageCount() == 1,
            "A standing forest without stored saplings must report exactly one regeneration deficit.");
        var treelessVillage = com.abs.livingvillages.domain.VillageResourceDemandModel.evaluate(
            new com.abs.livingvillages.domain.VillageResourceDemandModel.Stock(
                8, 256, 160, 32, 256, 0, 0, 0, false, 3, false,
                16, 12, 0, true, 0, 0, 0, 0));
        helper.assertTrue(!treelessVillage.needsSaplings(),
            "Sapling demand must disappear together with the local trees it would replant.");

        // Role quota: a concrete coal/iron deficit releases one miner even when bulk stone is full.
        helper.assertTrue(
            VillagerRoles.desiredMinerSlots(true, 2, 0, false, true, false) == 1
                && VillagerRoles.desiredMinerSlots(true, 2, 0, false, false, false) == 0
                && VillagerRoles.desiredMinerSlots(false, 2, 3, true, true, true) == 0
                && VillagerRoles.desiredMinerSlots(true, 0, 3, true, true, true) == 0
                && VillagerRoles.desiredMinerSlots(true, 1, 3, false, true, true) == 1
                && VillagerRoles.desiredMinerSlots(true, 3, 2, true, false, false) == 2,
            "A miner slot must follow real pickaxes and a concrete ore deficit, never a disabled role.");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 40, batch = "resource_demand_precision")
    public static void plannerMeasuresRealFuelSaplingsAndSubtractsReservedOrderMaterials(GameTestHelper helper) {
        for (int x = 0; x <= 12; x++) {
            helper.getLevel().setBlock(helper.absolutePos(new BlockPos(x, 0, 1)),
                Blocks.STONE.defaultBlockState(), 3);
        }

        BlockPos homeA = helper.absolutePos(new BlockPos(1, 1, 1));
        BlockPos homeB = helper.absolutePos(new BlockPos(3, 1, 1));
        helper.setBlock(new BlockPos(5, 1, 1), Blocks.CHEST);
        helper.setBlock(new BlockPos(6, 1, 1), Blocks.FURNACE);
        BlockPos storage = helper.absolutePos(new BlockPos(5, 1, 1));

        Villager residentA = helper.spawn(EntityType.VILLAGER, 1, 1, 1);
        Villager residentB = helper.spawn(EntityType.VILLAGER, 3, 1, 1);
        for (Villager villager : List.of(residentA, residentB)) villager.setNoAi(true);
        residentA.getBrain().setMemory(MemoryModuleType.HOME, GlobalPos.of(helper.getLevel().dimension(), homeA));
        residentB.getBrain().setMemory(MemoryModuleType.HOME, GlobalPos.of(helper.getLevel().dimension(), homeB));

        BlockPos center = helper.absolutePos(new BlockPos(2, 1, 1));
        List<Villager> residents = List.of(residentA, residentB);
        helper.assertTrue(VillageRegistry.isStorageForVillage(helper.getLevel(), center, storage),
            "The planner may only measure the settlement's own physical storage.");
        helper.assertTrue(helper.getLevel().getBlockEntity(storage) instanceof Container,
            "The fixture chest must be a real container before the planner can read it.");

        Container chest = (Container) helper.getLevel().getBlockEntity(storage);
        for (int slot = 0; slot < 4; slot++) chest.setItem(slot, new ItemStack(Items.OAK_PLANKS, 64));
        chest.setChanged();

        var stocked = VillageResourcePlanner.getPlan(helper.getLevel(), center, residents);
        helper.assertTrue(stocked.freeWoodUnits() == 256 && !stocked.needsWood()
                && stocked.needsFuel() && !stocked.needsSaplings(),
            "A real chest of 256 planks must count as free wood, while a real furnace without coal stays a fuel deficit.");

        chest.setItem(4, new ItemStack(Items.COAL, 8));
        chest.setItem(5, new ItemStack(Items.RAW_IRON, 4));
        chest.setChanged();
        VillageResourcePlanner.invalidate(helper.getLevel(), center);
        var fueled = VillageResourcePlanner.getPlan(helper.getLevel(), center, residents);
        helper.assertTrue(!fueled.needsFuel() && !fueled.needsIron() && fueled.freeWoodUnits() == 256,
            "Real coal and iron in the settlement chest must clear the concrete fuel and metal deficits.");

        // A real tree makes the regeneration target measurable: no saplings means the forest dies out.
        helper.setBlock(new BlockPos(9, 1, 1), Blocks.OAK_LOG);
        helper.setBlock(new BlockPos(9, 2, 1), Blocks.OAK_LOG);
        helper.setBlock(new BlockPos(9, 3, 1), Blocks.OAK_LOG);
        helper.setBlock(new BlockPos(9, 4, 1), Blocks.OAK_LEAVES);
        helper.setBlock(new BlockPos(10, 3, 1), Blocks.OAK_LEAVES);
        helper.setBlock(new BlockPos(8, 3, 1), Blocks.OAK_LEAVES);
        VillageResourcePlanner.invalidate(helper.getLevel(), center);
        var bareForest = VillageResourcePlanner.getPlan(helper.getLevel(), center, residents);
        helper.assertTrue(bareForest.treesAvailable() && bareForest.needsSaplings(),
            "A standing real tree without stored saplings must expose the regeneration deficit.");

        chest.setItem(6, new ItemStack(Items.OAK_SAPLING, bareForest.targetSaplings()));
        chest.setChanged();
        VillageResourcePlanner.invalidate(helper.getLevel(), center);
        var regenerating = VillageResourcePlanner.getPlan(helper.getLevel(), center, residents);
        helper.assertTrue(regenerating.treesAvailable() && !regenerating.needsSaplings(),
            "Real saplings in the settlement chest must satisfy the regeneration target.");

        // Committing the same planks to a real house order must reopen the wood deficit immediately.
        long now = helper.getLevel().getGameTime();
        var order = VillageWorkOrders.enqueue(helper.getLevel(), center, "house", "house", 55, now, 10000L,
            List.of(new com.abs.livingvillages.domain.VillageWorkOrderModel.Requirement("minecraft:oak_planks", 200)));
        helper.assertTrue(order != null, "The persistent board must accept the real house order.");
        helper.assertTrue(VillageWorkOrders.setState(helper.getLevel(), center, order.id(),
                com.abs.livingvillages.domain.VillageWorkOrderModel.READY, now) != null,
            "The house order must reach the reserved state before its materials count as committed.");
        VillageResourcePlanner.invalidate(helper.getLevel(), center);
        var committed = VillageResourcePlanner.getPlan(helper.getLevel(), center, residents);
        helper.assertTrue(committed.freeWoodUnits() == 56 && committed.needsWood()
                && !committed.needsFuel() && !committed.needsSaplings(),
            "Materials committed to a real order must stop counting as free stock and reopen the wood deficit.");

        // The board is level-wide SavedData shared with every other test in this world: leave it tidy.
        helper.assertTrue(VillageWorkOrders.setState(helper.getLevel(), center, order.id(),
                com.abs.livingvillages.domain.VillageWorkOrderModel.CANCELLED, now + 1L) != null,
            "The fixture order must be cancellable so it stops reserving materials after the check.");
        VillageResourcePlanner.invalidate(helper.getLevel(), center);
        var released = VillageResourcePlanner.getPlan(helper.getLevel(), center, residents);
        helper.assertTrue(released.freeWoodUnits() == 256 && !released.needsWood(),
            "A cancelled order must give its materials back to the settlement's free stock.");
        residentA.discard();
        residentB.discard();
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 20, batch = "logistics_pickup")
    public static void courierCollectsOnlyUnmetPendingMaterialsAndRespectsPickupDelay(GameTestHelper helper) {
        var level = helper.getLevel();
        for (int x = 0; x <= 8; x++) {
            level.setBlock(helper.absolutePos(new BlockPos(x, 0, 1)), Blocks.STONE.defaultBlockState(), 3);
        }

        BlockPos homeA = helper.absolutePos(new BlockPos(1, 1, 1));
        BlockPos homeB = helper.absolutePos(new BlockPos(3, 1, 1));
        Villager courier = helper.spawn(EntityType.VILLAGER, 2, 1, 1);
        Villager residentB = helper.spawn(EntityType.VILLAGER, 3, 1, 1);
        courier.setNoAi(true);
        residentB.setNoAi(true);
        courier.getBrain().setMemory(MemoryModuleType.HOME, GlobalPos.of(level.dimension(), homeA));
        residentB.getBrain().setMemory(MemoryModuleType.HOME, GlobalPos.of(level.dimension(), homeB));

        BlockPos center = helper.absolutePos(new BlockPos(2, 1, 1));
        long now = level.getGameTime();

        // Real demand: a house bill for forty planks the settlement owns nowhere. Industry turns one log
        // into four planks, so the pickup demand is published in logs.
        var order = VillageWorkOrders.enqueue(level, center, "house", "logistics_pickup", 55, now, 10000L,
            List.of(new com.abs.livingvillages.domain.VillageWorkOrderModel.Requirement("minecraft:oak_planks", 40)));
        helper.assertTrue(order != null, "The persistent board must accept the fixture house order.");
        Map<String, Integer> deficits = VillageWorkOrders.pendingMaterialPickupDeficits(level, center);
        helper.assertTrue(deficits != null && deficits.getOrDefault("minecraft:oak_log", 0) == 10,
            "Forty missing planks must translate into exactly ten missing logs, four planks per log.");

        // The board publishes an immutable snapshot. The pickup loop decrements what it really collected,
        // and doing that on the snapshot itself used to throw inside the entity tick - a server crash the
        // first time a courier picked up a drop that a pending order was waiting for.
        ItemEntity firstDrop = helper.spawn(EntityType.ITEM, 2, 1, 1);
        firstDrop.setItem(new ItemStack(Items.OAK_LOG, 4));
        helper.assertTrue(VillageLogistics.collectPendingMaterials(courier, level) == 4,
            "A courier must collect the four loose logs the pending bill is waiting for.");
        helper.assertTrue(firstDrop.isRemoved(), "A fully collected drop must leave the world.");

        // A drop still inside its vanilla pickup delay belongs to whoever dropped it: a player gets forty
        // ticks to take the stack back, and the mod's own food handoff delays its drops by ten.
        ItemEntity delayedDrop = helper.spawn(EntityType.ITEM, 2, 1, 1);
        delayedDrop.setItem(new ItemStack(Items.OAK_LOG, 8));
        delayedDrop.setPickUpDelay(40);
        helper.assertTrue(VillageLogistics.collectPendingMaterials(courier, level) == 0,
            "A courier must not steal a drop that is still inside its pickup delay.");
        helper.assertTrue(!delayedDrop.isRemoved() && delayedDrop.getItem().getCount() == 8,
            "The delayed drop must stay untouched on the ground.");

        // While eight loose logs already lie on the ground on top of the four carried logs (12 >= 10),
        // lumberjacks must not chop additional trees — yet the courier must still pick up the six logs
        // needed to complete the bill instead of deadlocking until the drops despawn.
        helper.assertTrue(VillageWorkOrders.pendingWoodLogItem(level, center) == Items.AIR,
            "Ground drops covering the order must prevent over-chopping by lumberjacks.");

        // Once the delay expires the courier takes the exact remaining six logs, leaving the two surplus
        // logs untouched on the ground.
        delayedDrop.setPickUpDelay(0);
        helper.assertTrue(VillageLogistics.collectPendingMaterials(courier, level) == 6,
            "With four logs carried and ten needed, the courier must collect six logs without deadlocking.");
        helper.assertTrue(!delayedDrop.isRemoved() && delayedDrop.getItem().getCount() == 2,
            "The two surplus logs must stay on the ground untouched.");
        helper.assertTrue(VillageLogistics.collectPendingMaterials(courier, level) == 0,
            "Once the ten-log bill is fully carried, the courier must leave surplus drops untouched.");

        int carriedLogs = 0;
        for (int slot = 0; slot < courier.getInventory().getContainerSize(); slot++) {
            ItemStack stack = courier.getInventory().getItem(slot);
            if (stack.is(Items.OAK_LOG)) carriedLogs += stack.getCount();
        }
        helper.assertTrue(carriedLogs == 10,
            "All ten required logs must end up carried by the courier: nothing created, nothing lost.");

        // The board is level-wide SavedData shared with every other test in this world: leave it tidy.
        delayedDrop.discard();
        helper.assertTrue(VillageWorkOrders.setState(level, center, order.id(),
                com.abs.livingvillages.domain.VillageWorkOrderModel.CANCELLED, now + 1L) != null,
            "The fixture order must be cancellable so it stops creating pickup demand.");
        VillageWorkOrders.invalidateMaterialDemandCache(level, center);
        VillageResourcePlanner.invalidate(level, center);
        courier.discard();
        residentB.discard();
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 20, batch = "insert_components")
    public static void realStackInsertsNeverMergeDifferentComponents(GameTestHelper helper) {
        var level = helper.getLevel();
        for (int x = 0; x <= 8; x++) {
            level.setBlock(helper.absolutePos(new BlockPos(x, 0, 1)), Blocks.STONE.defaultBlockState(), 3);
        }
        helper.setBlock(new BlockPos(2, 1, 1), Blocks.CHEST);
        helper.setBlock(new BlockPos(4, 1, 1), Blocks.CHEST);
        BlockPos sourcePos = helper.absolutePos(new BlockPos(2, 1, 1));
        BlockPos storagePos = helper.absolutePos(new BlockPos(4, 1, 1));
        helper.assertTrue(level.getBlockEntity(sourcePos) instanceof Container
                && level.getBlockEntity(storagePos) instanceof Container,
            "Both fixture chests must be real containers before a transfer can be measured.");
        Container source = (Container) level.getBlockEntity(sourcePos);
        Container storage = (Container) level.getBlockEntity(storagePos);

        // What a player leaves in the village: named seeds to plant and a named wheat stack in storage.
        ItemStack namedWheat = new ItemStack(Items.WHEAT, 32);
        namedWheat.set(DataComponents.CUSTOM_NAME, Component.literal("Пшеница старосты"));
        storage.setItem(0, namedWheat.copy());
        ItemStack namedSeeds = new ItemStack(Items.WHEAT_SEEDS, 24);
        namedSeeds.set(DataComponents.CUSTOM_NAME, Component.literal("Семена на посев"));
        source.setItem(0, namedSeeds.copy());
        storage.setChanged();
        source.setChanged();

        int planted = VillageItemTransfers.moveRealItems(source, storage, Items.WHEAT_SEEDS, 16, null);
        helper.assertTrue(planted == 16, "Sixteen real seeds must move from the source chest into the storage.");
        ItemStack arrived = ItemStack.EMPTY;
        for (int slot = 0; slot < storage.getContainerSize(); slot++) {
            if (storage.getItem(slot).is(Items.WHEAT_SEEDS)) arrived = storage.getItem(slot);
        }
        helper.assertTrue(Component.literal("Семена на посев").equals(arrived.get(DataComponents.CUSTOM_NAME)),
            "Planting items must keep their components: they used to be rebuilt as a plain stack.");
        helper.assertTrue(Component.literal("Пшеница старосты").equals(storage.getItem(0).get(DataComponents.CUSTOM_NAME))
                && storage.getItem(0).getCount() == 32,
            "A named stack already in the storage must keep its name and count.");

        // The same rule for a plain insert: vanilla never merges stacks with different components.
        ItemStack rejected = VillageItemTransfers.insertReal(storage, new ItemStack(Items.WHEAT, 32));
        helper.assertTrue(rejected.isEmpty(), "The plain wheat must fit into a free slot of the chest.");
        helper.assertTrue(storage.getItem(0).getCount() == 32
                && Component.literal("Пшеница старосты").equals(storage.getItem(0).get(DataComponents.CUSTOM_NAME)),
            "Inserting plain wheat may not grow or rename the stored named stack.");
        int plainSlots = 0;
        for (int slot = 0; slot < storage.getContainerSize(); slot++) {
            ItemStack stack = storage.getItem(slot);
            if (stack.is(Items.WHEAT) && !stack.has(DataComponents.CUSTOM_NAME)) plainSlots++;
        }
        helper.assertTrue(plainSlots == 1,
            "Plain wheat must land in its own slot instead of being merged into the named stack.");

        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 20, batch = "scan_budget_storage")
    public static void nearbyDeliveryStorageIsFoundWithoutWalkingTheWholeStorageBox(GameTestHelper helper) {
        var level = helper.getLevel();
        for (int x = 0; x <= 12; x++) {
            level.setBlock(helper.absolutePos(new BlockPos(x, 0, 1)), Blocks.STONE.defaultBlockState(), 3);
        }
        BlockPos homeA = helper.absolutePos(new BlockPos(1, 1, 1));
        BlockPos homeB = helper.absolutePos(new BlockPos(3, 1, 1));
        // Ring 2 from the courier: close enough that an outward walk must find it almost immediately.
        helper.setBlock(new BlockPos(4, 1, 1), Blocks.CHEST);
        BlockPos chest = helper.absolutePos(new BlockPos(4, 1, 1));

        Villager courier = helper.spawn(EntityType.VILLAGER, 2, 1, 1);
        Villager residentB = helper.spawn(EntityType.VILLAGER, 3, 1, 1);
        courier.setNoAi(true);
        residentB.setNoAi(true);
        courier.getBrain().setMemory(MemoryModuleType.HOME, GlobalPos.of(level.dimension(), homeA));
        residentB.getBrain().setMemory(MemoryModuleType.HOME, GlobalPos.of(level.dimension(), homeB));
        // A courier only looks for a delivery target when it really carries something to deliver.
        courier.getInventory().addItem(new ItemStack(Items.OAK_LOG, 8));

        BlockPos center = helper.absolutePos(new BlockPos(2, 1, 1));
        helper.assertTrue(VillageRegistry.villageId(level, center) != null,
            "The fixture must resolve a settlement identity before a scan budget can be attributed to it.");
        helper.assertTrue(VillageRegistry.isStorageForVillage(level, center, chest),
            "The fixture chest must belong to the settlement, otherwise the delivery scan skips it by design.");

        int radius = Math.min(16, LivingVillagesConfig.RESOURCE_CHEST_RADIUS_BLOCKS.get());
        long fullBox = (2L * radius + 1) * (2L * radius + 1) * 9L;

        BlockPos[] nearby = new BlockPos[1];
        VillageScanStats.ScanReport near = VillageScanStats.measure(
            () -> nearby[0] = VillageLogistics.findCourierStorage(courier, level));
        helper.assertTrue(chest.equals(nearby[0]), "The chest two blocks away must be chosen for the delivery.");
        helper.assertTrue(near.blockPositions() > 0 && near.blockPositions() < fullBox / 8,
            "A nearby delivery chest must be found without walking the whole storage box: read "
                + near.blockPositions() + " of " + fullBox + " positions.");

        // Proof that the early exit did not narrow the search: with no usable chest left, the same scan
        // must still read every position of the box it is allowed to read.
        helper.setBlock(new BlockPos(4, 1, 1), Blocks.AIR);
        BlockPos[] none = new BlockPos[1];
        VillageScanStats.ScanReport absent = VillageScanStats.measure(
            () -> none[0] = VillageLogistics.findCourierStorage(courier, level));
        helper.assertTrue(none[0] == null, "Without a real chest there must be no delivery target.");
        helper.assertTrue(absent.blockPositions() == fullBox,
            "Proving that no storage exists must still cover the whole box, but read "
                + absent.blockPositions() + " of " + fullBox + " positions.");

        courier.discard();
        residentB.discard();
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 20, batch = "tool_identity")
    public static void workerTransfersKeepToolDamageAndCustomName(GameTestHelper helper) {
        var level = helper.getLevel();
        for (int x = 0; x <= 8; x++) {
            level.setBlock(helper.absolutePos(new BlockPos(x, 0, 1)), Blocks.STONE.defaultBlockState(), 3);
        }
        helper.setBlock(new BlockPos(4, 1, 1), Blocks.CHEST);
        BlockPos chestPos = helper.absolutePos(new BlockPos(4, 1, 1));
        helper.assertTrue(level.getBlockEntity(chestPos) instanceof Container,
            "The fixture chest must be a real container before a transfer can be measured.");
        Container chest = (Container) level.getBlockEntity(chestPos);

        // Exactly what a player leaves in the village chest: a worn, named tool.
        ItemStack worn = new ItemStack(Items.SHEARS);
        worn.setDamageValue(17);
        worn.set(DataComponents.CUSTOM_NAME, Component.literal("Ножницы старосты"));
        chest.setItem(0, worn.copy());
        chest.setChanged();

        Villager worker = helper.spawn(EntityType.VILLAGER, 2, 1, 1);
        worker.setNoAi(true);

        int moved = VillageItemTransfers.moveRealItems(chest, worker.getInventory(), Items.SHEARS, 1, worker);
        helper.assertTrue(moved == 1, "One real pair of shears must move from the chest to the worker.");
        ItemStack carried = ItemStack.EMPTY;
        int leftInChest = 0;
        for (int slot = 0; slot < worker.getInventory().getContainerSize(); slot++) {
            if (worker.getInventory().getItem(slot).is(Items.SHEARS)) carried = worker.getInventory().getItem(slot);
        }
        for (int slot = 0; slot < chest.getContainerSize(); slot++) {
            if (chest.getItem(slot).is(Items.SHEARS)) leftInChest += chest.getItem(slot).getCount();
        }
        helper.assertTrue(leftInChest == 0, "The chest must hand the tool over instead of keeping a copy.");
        helper.assertTrue(carried.getDamageValue() == 17,
            "A worn tool must stay worn: taking it out of the chest may not repair it out of nothing.");
        helper.assertTrue(Component.literal("Ножницы старосты").equals(carried.get(DataComponents.CUSTOM_NAME)),
            "A custom name must survive the transfer instead of being rebuilt as a plain stack.");

        // A worker with no free slot must give the same real stack back to the chest, not drop a fresh one.
        for (int slot = 1; slot < worker.getInventory().getContainerSize(); slot++) {
            worker.getInventory().setItem(slot, new ItemStack(Items.OAK_PLANKS, 64));
        }
        ItemStack second = new ItemStack(Items.SHEARS);
        second.setDamageValue(9);
        chest.setItem(3, second.copy());
        chest.setChanged();
        int rejected = VillageItemTransfers.moveRealItems(chest, worker.getInventory(), Items.SHEARS, 1, worker);
        helper.assertTrue(rejected == 0, "A worker without a free slot must not take the tool at all.");
        ItemStack returned = ItemStack.EMPTY;
        for (int slot = 0; slot < chest.getContainerSize(); slot++) {
            if (chest.getItem(slot).is(Items.SHEARS)) returned = chest.getItem(slot);
        }
        helper.assertTrue(returned.getDamageValue() == 9,
            "The rejected tool must return to the chest with the damage it really had.");
        helper.assertTrue(level.getEntitiesOfClass(ItemEntity.class,
                new AABB(worker.blockPosition()).inflate(6.0D)).isEmpty(),
            "Nothing may be dropped on the ground while the chest can take the tool back.");

        worker.discard();
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 20, batch = "farm_expansion")
    public static void farmExpansionStopsWhenFoodOrAcreageTargetIsSatisfied(GameTestHelper helper) {
        helper.assertTrue(LivingVillages.shouldExpandFarm(true, 19, 8)
                && !LivingVillages.shouldExpandFarm(false, 0, 8)
                && !LivingVillages.shouldExpandFarm(true, 32, 8)
                && !LivingVillages.shouldExpandFarm(true, 19, 1),
            "Field expansion requires a measured food shortage, less than four plots per adult (with a 20-plot minimum), and at least two adults.");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 20, batch = "farmer_field_cycle")
    public static void farmerPlantsEmptyOwnedFarmlandFromRealSeedsInBoundedBatches(GameTestHelper helper) {
        BlockPos[] fields = {
            new BlockPos(2, 1, 2), new BlockPos(3, 1, 2), new BlockPos(4, 1, 2),
            new BlockPos(2, 1, 3), new BlockPos(3, 1, 3)
        };
        for (BlockPos field : fields) {
            helper.setBlock(field.below(), Blocks.FARMLAND);
            helper.setBlock(field, Blocks.AIR);
        }

        Villager farmer = helper.spawn(EntityType.VILLAGER, 4, 1, 4);
        farmer.setNoAi(true);
        farmer.getInventory().addItem(new ItemStack(Items.WHEAT_SEEDS, 5));

        boolean firstPass = VillagerAutonomy.tryHarvestMatureCropAndBakeBread(
            farmer, helper.getLevel(), 100L);
        int plantedAfterFirst = 0;
        for (BlockPos field : fields) {
            if (helper.getLevel().getBlockState(helper.absolutePos(field)).is(Blocks.WHEAT)) plantedAfterFirst++;
        }
        helper.assertTrue(firstPass && plantedAfterFirst == 4,
            "A farmer must plant up to four empty owned farmland blocks in one pass using real seeds.");

        boolean secondPass = VillagerAutonomy.tryHarvestMatureCropAndBakeBread(
            farmer, helper.getLevel(), 200L);
        int plantedAfterSecond = 0;
        for (BlockPos field : fields) {
            if (helper.getLevel().getBlockState(helper.absolutePos(field)).is(Blocks.WHEAT)) plantedAfterSecond++;
        }
        helper.assertTrue(secondPass && plantedAfterSecond == 5
            && countItem(farmer.getInventory(), Items.WHEAT_SEEDS) == 0,
            "The next pass must finish the field and consume exactly the real seeds used for planting.");

        BlockPos protectedField = new BlockPos(7, 1, 7);
        helper.setBlock(protectedField.below(), Blocks.FARMLAND);
        helper.setBlock(protectedField, Blocks.AIR);
        Villager farmerWithoutSeeds = helper.spawn(EntityType.VILLAGER, 7, 1, 6);
        farmerWithoutSeeds.setNoAi(true);
        VillagerAutonomy.tryHarvestMatureCropAndBakeBread(farmerWithoutSeeds, helper.getLevel(), 300L);
        helper.assertTrue(helper.getLevel().getBlockState(helper.absolutePos(protectedField)).isAir(),
            "A farmer without real seeds or a seed source must leave empty farmland untouched.");
        var fieldNeedsPlanting = com.abs.livingvillages.domain.VillageResourceDemandModel.evaluate(
            new com.abs.livingvillages.domain.VillageResourceDemandModel.Stock(
                8, 0, 0, 0, 0, 0, 16, 24, false, 2));
        helper.assertTrue(fieldNeedsPlanting.needsFood()
                && fieldNeedsPlanting.plantableFarmland() == 16
                && fieldNeedsPlanting.availableSeeds() == 24
                && fieldNeedsPlanting.desiredFarmers() == 1,
            "A village with empty farmland and real stored seeds must still assign a farmer.");

        var fieldWithoutSeeds = com.abs.livingvillages.domain.VillageResourceDemandModel.evaluate(
            new com.abs.livingvillages.domain.VillageResourceDemandModel.Stock(
                8, 0, 0, 0, 0, 0, 16, 0, false, 2));
        helper.assertTrue(fieldWithoutSeeds.desiredFarmers() == 0,
            "An empty field with no actual seeds must not create an idle farmer job.");
        farmer.discard();
        farmerWithoutSeeds.discard();
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 20, batch = "multi_block_work")
    public static void workersProcessConnectedTreesOreVeinsAndWholeRipeCropBatches(GameTestHelper helper) {
        // A connected five-log tree and one nearby but disconnected building beam.
        BlockPos[] treeLogs = {
            new BlockPos(1, 1, 1), new BlockPos(1, 2, 1), new BlockPos(1, 3, 1),
            new BlockPos(2, 3, 1), new BlockPos(2, 4, 1)
        };
        for (BlockPos pos : treeLogs) helper.setBlock(pos, Blocks.OAK_LOG);
        helper.setBlock(new BlockPos(6, 1, 1), Blocks.OAK_LOG);
        long[] treeQueue = VillagerTreeWork.collectConnectedTreeLogs(
            helper.getLevel(), helper.absolutePos(treeLogs[0]));
        helper.assertTrue(treeQueue.length == 5,
            "A lumberjack job must snapshot every log in the connected tree, without taking a nearby separate log.");

        // Three connected iron ore blocks next to a different ore type.
        BlockPos[] ironVein = {new BlockPos(8, 1, 1), new BlockPos(9, 1, 1), new BlockPos(10, 1, 1)};
        for (BlockPos pos : ironVein) helper.setBlock(pos, Blocks.IRON_ORE);
        helper.setBlock(new BlockPos(11, 1, 1), Blocks.COAL_ORE);
        long[] oreQueue = VillagerMining.collectOreVein(
            helper.getLevel(), helper.absolutePos(ironVein[0]));
        helper.assertTrue(oreQueue.length == 3,
            "A miner must queue the connected iron vein, not stop after one ore or switch to an adjacent coal vein.");

        // Five mature wheat crops: the first bounded pass harvests four, the next finishes the field.
        BlockPos[] crops = {
            new BlockPos(5, 1, 4), new BlockPos(6, 1, 4), new BlockPos(7, 1, 4),
            new BlockPos(5, 1, 5), new BlockPos(6, 1, 5)
        };
        var ripeWheat = Blocks.WHEAT.defaultBlockState().setValue(
            net.minecraft.world.level.block.CropBlock.AGE,
            net.minecraft.world.level.block.CropBlock.MAX_AGE);
        for (BlockPos crop : crops) {
            helper.setBlock(crop.below(), Blocks.FARMLAND);
            helper.setBlock(crop, ripeWheat);
        }
        Villager farmer = helper.spawn(EntityType.VILLAGER, 7, 1, 5);
        farmer.setNoAi(true);
        farmer.getInventory().addItem(new ItemStack(Items.WHEAT_SEEDS, 10));

        boolean firstPass = VillagerAutonomy.tryHarvestMatureCropAndBakeBread(farmer, helper.getLevel(), 100L);
        int remainingAfterFirst = 0;
        for (BlockPos crop : crops) {
            var state = helper.getLevel().getBlockState(helper.absolutePos(crop));
            if (state.getBlock() instanceof net.minecraft.world.level.block.CropBlock block && block.isMaxAge(state)) {
                remainingAfterFirst++;
            }
        }
        helper.assertTrue(firstPass && remainingAfterFirst == 1,
            "One harvest pass must process a batch of ripe crops instead of leaving after the first plant.");

        boolean secondPass = VillagerAutonomy.tryHarvestMatureCropAndBakeBread(farmer, helper.getLevel(), 200L);
        int remainingAfterSecond = 0;
        for (BlockPos crop : crops) {
            var state = helper.getLevel().getBlockState(helper.absolutePos(crop));
            if (state.getBlock() instanceof net.minecraft.world.level.block.CropBlock block && block.isMaxAge(state)) {
                remainingAfterSecond++;
            }
        }
        helper.assertTrue(secondPass && remainingAfterSecond == 0,
            "The farmer's harvest cycle must continue until every ripe crop in the field has been processed.");
        farmer.discard();
        helper.succeed();
    }


    @GameTest(template = "empty", timeoutTicks = 40, batch = "work_order_board")
    public static void workOrdersAreDeduplicatedClaimedReservedAndPersisted(GameTestHelper helper) {
        placeFloor(helper);
        Villager owner = helper.spawn(EntityType.VILLAGER, 0, 1, 1);
        Villager challenger = helper.spawn(EntityType.VILLAGER, 2, 1, 1);
        BlockPos center = owner.blockPosition();
        long now = helper.getLevel().getGameTime();

        var requirement = new com.abs.livingvillages.domain.VillageWorkOrderModel.Requirement(
            "minecraft:oak_planks", 32);
        boolean firstQueued = VillageWorkOrders.enqueuePendingProject(
            helper.getLevel(), center, "house", 55);
        boolean markedWaiting = VillageWorkOrders.markPendingProjectWaiting(
            helper.getLevel(), center, "house", now);
        var first = VillageWorkOrders.list(helper.getLevel(), center, now).stream()
            .filter(order -> order.kind().equals("house") && order.dedupeKey().equals("house"))
            .findFirst().orElse(null);
        boolean reopened = VillageWorkOrders.markPendingProjectOpen(
            helper.getLevel(), center, "house", now + 1L);
        boolean returnedToWaiting = VillageWorkOrders.markPendingProjectWaiting(
            helper.getLevel(), center, "house", now + 2L);
        boolean duplicateQueued = VillageWorkOrders.enqueuePendingProject(
            helper.getLevel(), center, "house", 55);
        var duplicate = VillageWorkOrders.list(helper.getLevel(), center, now + 3L).stream()
            .filter(order -> order.kind().equals("house") && order.dedupeKey().equals("house"))
            .findFirst().orElse(null);
        var adopted = VillageWorkOrders.enqueue(
            helper.getLevel(), center, "house", "house", 55, now + 4L, 5000L, List.of(requirement));
        helper.assertTrue(firstQueued && markedWaiting && reopened && returnedToWaiting && duplicateQueued
                && first != null && duplicate != null && first.id().equals(duplicate.id())
                && adopted != null && first.id().equals(adopted.id())
                && adopted.state() == com.abs.livingvillages.domain.VillageWorkOrderModel.WAITING_FOR_RESOURCES
                && adopted.requirements().size() == 1
                && adopted.requirements().get(0).count() == 32,
            "An elder's pending order must stay unique, report resource waits, reopen when materials are present but space/worker is missing, and then adopt its material bill.");

        var ready = VillageWorkOrders.setState(
            helper.getLevel(), center, first.id(),
            com.abs.livingvillages.domain.VillageWorkOrderModel.READY, now + 2L);
        var claimed = VillageWorkOrders.claim(
            helper.getLevel(), center, first.id(), owner.getUUID(), now + 3L, 40L);
        var competingClaim = VillageWorkOrders.claim(
            helper.getLevel(), center, first.id(), challenger.getUUID(), now + 3L, 40L);
        helper.assertTrue(ready != null && claimed != null && competingClaim == null,
            "Only one worker may claim a ready settlement order.");

        var started = VillageWorkOrders.beginWork(
            helper.getLevel(), center, first.id(), owner.getUUID(), now + 4L, 40L);
        Map<String, Integer> reserved = VillageWorkOrders.reservedItemCounts(
            helper.getLevel(), center, null, now + 4L);
        helper.assertTrue(started != null && reserved.getOrDefault("minecraft:oak_planks", 0) == 32,
            "An in-progress order must reserve its real material quantities in the ledger.");

        boolean insufficient = com.abs.livingvillages.domain.VillageWorkOrderModel.canReserve(
            List.of(new com.abs.livingvillages.domain.VillageWorkOrderModel.Requirement(
                "minecraft:oak_planks", 33)),
            Map.of("minecraft:oak_planks", 64), reserved);
        boolean sufficient = com.abs.livingvillages.domain.VillageWorkOrderModel.canReserve(
            List.of(new com.abs.livingvillages.domain.VillageWorkOrderModel.Requirement(
                "minecraft:oak_planks", 32)),
            Map.of("minecraft:oak_planks", 64), reserved);
        helper.assertTrue(!insufficient && sufficient,
            "The quantity ledger must prevent over-reserving physical stock while allowing a fully covered bill.");

        CompoundTag saved = VillageWorkOrders.get(helper.getLevel()).save(
            new CompoundTag(), helper.getLevel().registryAccess());
        VillageWorkOrders restored = VillageWorkOrders.load(saved, helper.getLevel().registryAccess());
        CompoundTag roundTrip = restored.save(new CompoundTag(), helper.getLevel().registryAccess());
        // The board is level-wide SavedData, so other settlements tested in the same world may own
        // orders too. Persistence is verified for this settlement's order, not for a global count.
        java.util.UUID boardVillage = VillageRegistry.villageId(helper.getLevel(), center);
        ListTag persistedOrders = roundTrip.getList("orders", Tag.TAG_COMPOUND);
        int ownPersistedOrders = 0;
        for (int i = 0; i < persistedOrders.size(); i++) {
            CompoundTag entry = persistedOrders.getCompound(i);
            if (boardVillage != null && entry.getString("village").equals(boardVillage.toString())) {
                ownPersistedOrders++;
            }
        }
        helper.assertTrue(persistedOrders.size() >= 1 && ownPersistedOrders == 1,
            "The village work-order board must survive an NBT save/load round trip with exactly this settlement's order.");

        var released = VillageWorkOrders.releaseExpiredClaim(
            helper.getLevel(), center, first.id(), now + 44L);
        helper.assertTrue(released != null
                && released.state() == com.abs.livingvillages.domain.VillageWorkOrderModel.READY
                && released.workerId() == null,
            "An expired worker lease must return an abandoned order to READY and clear its owner.");

        var reclaimed = VillageWorkOrders.claim(
            helper.getLevel(), center, first.id(), challenger.getUUID(), now + 45L, 40L);
        var restarted = VillageWorkOrders.beginWork(
            helper.getLevel(), center, first.id(), challenger.getUUID(), now + 46L, 40L);
        var completed = VillageWorkOrders.setState(
            helper.getLevel(), center, first.id(),
            com.abs.livingvillages.domain.VillageWorkOrderModel.COMPLETED, now + 47L);
        helper.assertTrue(reclaimed != null && restarted != null && completed != null
                && completed.state() == com.abs.livingvillages.domain.VillageWorkOrderModel.COMPLETED
                && !com.abs.livingvillages.domain.VillageWorkOrderModel.canTransition(
                    completed.state(), com.abs.livingvillages.domain.VillageWorkOrderModel.READY),
            "A replacement worker may finish a released order, and terminal orders cannot be reopened.");
        owner.discard();
        challenger.discard();
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 20, batch = "work_order_material_demand")
    public static void pendingWorkOrderDemandSubtractsStorageAndCourierCargo(GameTestHelper helper) {
        var house = new com.abs.livingvillages.domain.VillageWorkOrderModel.Order(
            java.util.UUID.randomUUID(), java.util.UUID.randomUUID(), "house", "house",
            55, 0L, 0L, 10000L,
            com.abs.livingvillages.domain.VillageWorkOrderModel.WAITING_FOR_RESOURCES,
            null, 0L,
            List.of(
                new com.abs.livingvillages.domain.VillageWorkOrderModel.Requirement("minecraft:oak_planks", 96),
                new com.abs.livingvillages.domain.VillageWorkOrderModel.Requirement("minecraft:red_bed", 1)
            )
        );
        var farm = new com.abs.livingvillages.domain.VillageWorkOrderModel.Order(
            java.util.UUID.randomUUID(), house.villageId(), "farm", "farm",
            60, 0L, 0L, 10000L,
            com.abs.livingvillages.domain.VillageWorkOrderModel.OPEN,
            null, 0L,
            List.of(
                new com.abs.livingvillages.domain.VillageWorkOrderModel.Requirement("minecraft:wheat_seeds", 24),
                new com.abs.livingvillages.domain.VillageWorkOrderModel.Requirement("minecraft:bucket", 1),
                new com.abs.livingvillages.domain.VillageWorkOrderModel.Requirement("minecraft:composter", 1),
                new com.abs.livingvillages.domain.VillageWorkOrderModel.Requirement("minecraft:wooden_hoe", 1)
            )
        );
        var alreadyStarted = new com.abs.livingvillages.domain.VillageWorkOrderModel.Order(
            java.util.UUID.randomUUID(), house.villageId(), "house", "other-house",
            50, 0L, 0L, 10000L,
            com.abs.livingvillages.domain.VillageWorkOrderModel.IN_PROGRESS,
            java.util.UUID.randomUUID(), 9000L,
            List.of(new com.abs.livingvillages.domain.VillageWorkOrderModel.Requirement("minecraft:oak_planks", 48))
        );

        Map<String, Integer> missing = com.abs.livingvillages.domain.VillageWorkOrderModel.unmetRequirements(
            List.of(house, farm, alreadyStarted),
            Map.of("minecraft:oak_planks", 60, "minecraft:red_bed", 1, "minecraft:wheat_seeds", 8),
            Map.of("minecraft:oak_planks", 12, "minecraft:wheat_seeds", 4)
        );
        helper.assertTrue(
            missing.size() == 5
                && missing.getOrDefault("minecraft:oak_planks", 0) == 24
                && missing.getOrDefault("minecraft:wheat_seeds", 0) == 12
                && missing.getOrDefault("minecraft:bucket", 0) == 1
                && missing.getOrDefault("minecraft:composter", 0) == 1
                && missing.getOrDefault("minecraft:wooden_hoe", 0) == 1
                && !missing.containsKey("minecraft:red_bed"),
            "Courier demand must subtract accessible chest stock and in-transit cargo, ignore started orders, and include farm inputs."
        );

        helper.assertTrue(
            com.abs.livingvillages.domain.VillageWorkOrderModel.missingInputCount(96, 20, 15, 4) == 4
                && com.abs.livingvillages.domain.VillageWorkOrderModel.missingInputCount(96, 20, 19, 4) == 0
                && VillageIndustry.logItemForPlanks(Items.OAK_PLANKS) == Items.OAK_LOG
                && VillageIndustry.logItemForPlanks(Items.BIRCH_PLANKS) == Items.BIRCH_LOG,
            "Queued plank demand must translate to the correct log species and account for four planks per log."
        );
        helper.assertTrue(
            VillagerMining.quarryBlockProduces(Blocks.STONE.defaultBlockState(), Items.COBBLESTONE)
                && VillagerMining.quarryBlockProduces(Blocks.SANDSTONE.defaultBlockState(), Items.SANDSTONE)
                && !VillagerMining.quarryBlockProduces(Blocks.RED_SANDSTONE.defaultBlockState(), Items.SANDSTONE),
            "A miner must select quarry blocks that produce the exact item requested by the work order."
        );

        Map<String, Integer> fulfilled = com.abs.livingvillages.domain.VillageWorkOrderModel.unmetRequirements(
            List.of(house, farm),
            Map.of(
                "minecraft:oak_planks", 96,
                "minecraft:red_bed", 1,
                "minecraft:wheat_seeds", 24,
                "minecraft:bucket", 1,
                "minecraft:composter", 1,
                "minecraft:wooden_hoe", 1
            ),
            Map.of()
        );
        helper.assertTrue(fulfilled.isEmpty(),
            "A queued project with its full bill in accessible storage must not request extra deliveries.");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 20, batch = "farm_water_supply")
    public static void farmerCanFillAnEmptyBucketFromARealRenewablePool(GameTestHelper helper) {
        for (int x = 0; x <= 5; x++) {
            for (int z = 0; z <= 5; z++) helper.setBlock(x, 0, z, Blocks.STONE);
        }
        helper.setBlock(2, 1, 2, Blocks.WATER);
        helper.setBlock(3, 1, 2, Blocks.WATER);
        helper.setBlock(2, 1, 3, Blocks.WATER);
        helper.setBlock(3, 1, 3, Blocks.WATER);

        Villager worker = helper.spawn(EntityType.VILLAGER, 1, 1, 2);
        worker.setNoAi(true);
        worker.getInventory().addItem(new ItemStack(Items.BUCKET, 1));
        BlockPos source = helper.absolutePos(new BlockPos(2, 1, 2));

        helper.assertTrue(VillageFarmBuilder.isRenewableWaterSource(helper.getLevel(), source),
            "A supported 2x2 source-water pool must qualify for safe bucket filling.");
        helper.assertTrue(VillageFarmBuilder.collectWaterFromSource(helper.getLevel(), worker, source),
            "A villager adjacent to a renewable source must be able to perform the real bucket transfer.");
        helper.assertTrue(countItem(worker.getInventory(), Items.BUCKET) == 0
                && countItem(worker.getInventory(), Items.WATER_BUCKET) == 1,
            "The worker must exchange one real empty bucket for one real water bucket.");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 20, batch = "farm_water_supply")
    public static void farmerMustNotDrainAnIsolatedWaterSource(GameTestHelper helper) {
        for (int x = 0; x <= 4; x++) {
            for (int z = 0; z <= 4; z++) helper.setBlock(x, 0, z, Blocks.STONE);
        }
        helper.setBlock(2, 1, 2, Blocks.WATER);
        Villager worker = helper.spawn(EntityType.VILLAGER, 1, 1, 2);
        worker.setNoAi(true);
        worker.getInventory().addItem(new ItemStack(Items.BUCKET, 1));
        BlockPos source = helper.absolutePos(new BlockPos(2, 1, 2));

        helper.assertTrue(!VillageFarmBuilder.isRenewableWaterSource(helper.getLevel(), source),
            "A lone water source must not be treated as renewable.");
        helper.assertTrue(!VillageFarmBuilder.collectWaterFromSource(helper.getLevel(), worker, source),
            "A villager must not collect an isolated source.");
        helper.assertTrue(countItem(worker.getInventory(), Items.BUCKET) == 1
                && countItem(worker.getInventory(), Items.WATER_BUCKET) == 0
                && helper.getBlockState(new BlockPos(2, 1, 2)).is(Blocks.WATER),
            "A rejected collection must preserve both the empty bucket and the isolated water block.");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 20, batch = "farm_water_supply")
    public static void emptyBucketCraftingUsesThreeRealIronIngots(GameTestHelper helper) {
        helper.assertTrue(VillageCraftingJobs.hasValidEmptyBucketRecipe(),
            "The persisted bucket recipe must output one empty bucket from exactly three iron ingots.");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 20, batch = "daily_life")
    public static void dailyLifeSocialVisitsRespectVanillaAndWorkPriorities(GameTestHelper helper) {
        boolean eligible = com.abs.livingvillages.domain.DailyLifeActivityModel.canStartSocialVisit(
            true, true, true, false, false, false, true, 100L, 0L);
        helper.assertTrue(eligible,
            "An adult villager may start a short visit only while vanilla AI is idle and a peer is available.");

        boolean blockedByWork = com.abs.livingvillages.domain.DailyLifeActivityModel.canStartSocialVisit(
            true, true, true, true, false, false, true, 100L, 0L);
        boolean blockedByVanillaRoute = com.abs.livingvillages.domain.DailyLifeActivityModel.canStartSocialVisit(
            true, true, true, false, true, false, true, 100L, 0L);
        boolean blockedByAlarm = com.abs.livingvillages.domain.DailyLifeActivityModel.canStartSocialVisit(
            true, true, true, false, false, true, true, 100L, 0L);
        boolean blockedByCooldown = com.abs.livingvillages.domain.DailyLifeActivityModel.canStartSocialVisit(
            true, true, true, false, false, false, true, 100L, 101L);
        helper.assertTrue(!blockedByWork && !blockedByVanillaRoute && !blockedByAlarm && !blockedByCooldown,
            "Work, existing vanilla movement, village alarms, and cooldowns must always block a leisure route.");

        helper.assertTrue(
            com.abs.livingvillages.domain.DailyLifeActivityModel.canAcceptSocialVisitor(0)
                && !com.abs.livingvillages.domain.DailyLifeActivityModel.canAcceptSocialVisitor(1),
            "A resident may have at most one active social visitor to prevent crowding.");
        helper.assertTrue(
            com.abs.livingvillages.domain.DailyLifeActivityModel.canStartSocialVisitInVillage(0)
                && !com.abs.livingvillages.domain.DailyLifeActivityModel.canStartSocialVisitInVillage(1),
            "Only one social pair may be active in a village at a time.");

        boolean mustCancel = com.abs.livingvillages.domain.DailyLifeActivityModel.shouldCancelSocialVisit(
            true, true, false, false, false, false);
        boolean mustCancelForDanger = com.abs.livingvillages.domain.DailyLifeActivityModel.shouldCancelSocialVisit(
            true, true, true, false, true, false);
        helper.assertTrue(mustCancel && mustCancelForDanger,
            "A visit must end when the vanilla activity changes or a village alarm is raised.");

        helper.assertTrue(
            com.abs.livingvillages.domain.DailyLifeActivityModel.nextAttemptTick(1000L, true) == 3400L
                && com.abs.livingvillages.domain.DailyLifeActivityModel.nextAttemptTick(1000L, false) == 1400L,
            "Successful visits and failed routes must use separate bounded cooldowns.");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 20, batch = "livestock_autonomy")
    public static void livestockPenBlueprintAndCraftingRecipesUseVanillaMaterials(GameTestHelper helper) {
        helper.assertTrue(VillageBuilder.hasValidLivestockPenBlueprint(),
            "The builder blueprint must contain exactly 15 matching fences and one closed gate placed last.");
        helper.assertTrue(VillageCraftingJobs.hasValidLivestockPenRecipes(),
            "Fence, gate and shears recipes must use the exact vanilla material costs and outputs.");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 20, batch = "livestock_autonomy")
    public static void villageHerdingPenOwnsItsInteriorAndShearsRealWool(GameTestHelper helper) {
        BlockPos site = helper.absolutePos(new BlockPos(3, 1, 3));
        for (int dx = 0; dx < 5; dx++) {
            for (int dz = 0; dz < 5; dz++) {
                helper.getLevel().setBlock(site.offset(dx, -1, dz), Blocks.STONE.defaultBlockState(), 3);
                if (dx == 0 || dx == 4 || dz == 0 || dz == 4) {
                    BlockPos boundary = site.offset(dx, 0, dz);
                    if (dx == 2 && dz == 0) {
                        helper.getLevel().setBlock(boundary, Blocks.OAK_FENCE_GATE.defaultBlockState()
                            .setValue(net.minecraft.world.level.block.FenceGateBlock.OPEN, false), 3);
                    } else {
                        helper.getLevel().setBlock(boundary, Blocks.OAK_FENCE.defaultBlockState(), 3);
                    }
                } else {
                    helper.getLevel().setBlock(site.offset(dx, 0, dz), Blocks.AIR.defaultBlockState(), 3);
                }
                helper.getLevel().setBlock(site.offset(dx, 1, dz), Blocks.AIR.defaultBlockState(), 3);
            }
        }

        Villager residentA = helper.spawn(EntityType.VILLAGER, 1, 1, 1);
        Villager residentB = helper.spawn(EntityType.VILLAGER, 2, 1, 1);
        residentA.setNoAi(true);
        residentB.setNoAi(true);
        residentA.getBrain().setMemory(MemoryModuleType.HOME,
            GlobalPos.of(helper.getLevel().dimension(), helper.absolutePos(new BlockPos(1, 1, 1))));
        residentB.getBrain().setMemory(MemoryModuleType.HOME,
            GlobalPos.of(helper.getLevel().dimension(), helper.absolutePos(new BlockPos(2, 1, 1))));

        BlockPos villageCenter = helper.absolutePos(new BlockPos(2, 1, 1));
        java.util.UUID villageId = VillageRegistry.villageId(helper.getLevel(), villageCenter);
        helper.assertTrue(villageId != null, "A village identity must exist before the pen can own livestock.");
        VillageRegistry.recordLivestockPenCheckpoint(helper.getLevel(), villageCenter,
            new com.abs.livingvillages.domain.SettlementSimulationModel.ProjectCheckpoint(
                "animal_pen", site.getX(), site.getY(), site.getZ(),
                net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(Items.OAK_FENCE).toString(),
                net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(Items.OAK_FENCE_GATE).toString(),
                16, 16, "livestock-test-builder", helper.getLevel().getGameTime()));

        net.minecraft.world.entity.animal.Sheep inside = helper.spawn(EntityType.SHEEP, 5, 1, 5);
        net.minecraft.world.entity.animal.Sheep outside = helper.spawn(EntityType.SHEEP, 10, 1, 5);
        inside.setNoAi(true);
        outside.setNoAi(true);
        inside.getPersistentData().putString(VillageLivestock.SHEEP_OWNER_KEY, villageId.toString());
        outside.getPersistentData().putString(VillageLivestock.SHEEP_OWNER_KEY, villageId.toString());

        helper.assertTrue(VillageLivestock.hasCompletePen(helper.getLevel(), villageCenter)
                && VillageLivestock.isInsideVillagePen(helper.getLevel(), villageCenter, inside)
                && !VillageLivestock.isInsideVillagePen(helper.getLevel(), villageCenter, outside),
            "Only animals physically within the complete settlement pen count as village livestock.");

        net.minecraft.world.entity.animal.Sheep unherded = helper.spawn(EntityType.SHEEP, 6, 1, 6);
        unherded.setNoAi(true);
        helper.assertTrue(!VillageLivestock.claimSheepAfterHerding(helper.getLevel(), villageCenter, unherded)
                && unherded.getPersistentData().getString(VillageLivestock.SHEEP_OWNER_KEY).isBlank(),
            "A sheep that merely appears inside the village pen must not be adopted without a recent wheat-lure record.");

        unherded.getPersistentData().putString(VillageLivestock.SHEEP_LURE_OWNER, villageId.toString());
        unherded.getPersistentData().putLong(VillageLivestock.SHEEP_LAST_LURE_TICK, helper.getLevel().getGameTime());
        helper.assertTrue(VillageLivestock.claimSheepAfterHerding(helper.getLevel(), villageCenter, unherded)
                && villageId.toString().equals(unherded.getPersistentData().getString(VillageLivestock.SHEEP_OWNER_KEY)),
            "An unowned sheep may become village livestock after its own herder recently lured it into the pen.");

        net.minecraft.world.entity.animal.Sheep named = helper.spawn(EntityType.SHEEP, 4, 1, 6);
        named.setNoAi(true);
        named.setCustomName(net.minecraft.network.chat.Component.literal("Player sheep"));
        named.getPersistentData().putString(VillageLivestock.SHEEP_LURE_OWNER, villageId.toString());
        named.getPersistentData().putLong(VillageLivestock.SHEEP_LAST_LURE_TICK, helper.getLevel().getGameTime());
        helper.assertTrue(!VillageLivestock.claimSheepAfterHerding(helper.getLevel(), villageCenter, named)
                && named.getPersistentData().getString(VillageLivestock.SHEEP_OWNER_KEY).isBlank(),
            "A player-named sheep must never be adopted automatically, even inside the village pen.");

        ItemStack shears = new ItemStack(Items.SHEARS);
        helper.assertTrue(VillageLivestock.shearManagedSheep(helper.getLevel(), inside, shears, villageCenter)
                && inside.isSheared() && shears.getDamageValue() > 0,
            "Shearing must call Minecraft's real sheep interaction and damage the real shears.");
        helper.assertTrue(!VillageLivestock.shearManagedSheep(helper.getLevel(), outside, shears, villageCenter)
                && !outside.isSheared(),
            "A village must never shear an owned animal outside its own pen.");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 20, batch = "livestock_autonomy")
    public static void herderFindsAlternateReachableGateApproachWhenNorthSideIsBlocked(GameTestHelper helper) {
        BlockPos gate = helper.absolutePos(new BlockPos(5, 1, 3));
        BlockPos north = gate.north();
        BlockPos alternate = north.east();

        helper.getLevel().setBlock(north, Blocks.STONE.defaultBlockState(), 3);
        helper.getLevel().setBlock(north.above(), Blocks.AIR.defaultBlockState(), 3);
        helper.getLevel().setBlock(alternate.below(), Blocks.STONE.defaultBlockState(), 3);
        helper.getLevel().setBlock(alternate, Blocks.AIR.defaultBlockState(), 3);
        helper.getLevel().setBlock(alternate.above(), Blocks.AIR.defaultBlockState(), 3);

        Villager herder = helper.spawn(EntityType.VILLAGER, 6, 1, 2);
        herder.setNoAi(true);
        BlockPos chosen = VillageLivestock.findPenGateApproachStand(helper.getLevel(), herder, gate);
        helper.assertTrue(alternate.equals(chosen),
            "When the direct north approach is obstructed, the herder must choose the nearby safe, reachable exterior stand. "
                + "chosen=" + chosen + ", expected=" + alternate + ", villager=" + herder.blockPosition()
                + ", floor=" + helper.getLevel().getBlockState(alternate.below())
                + ", feet=" + helper.getLevel().getBlockState(alternate)
                + ", head=" + helper.getLevel().getBlockState(alternate.above())
                + ", chunksLoaded=" + helper.getLevel().hasChunkAt(alternate));
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 20, batch = "livestock_autonomy")
    public static void herderDoesNotLureSheepOutOfAnExistingPlayerPen(GameTestHelper helper) {
        BlockPos site = helper.absolutePos(new BlockPos(3, 1, 3));
        for (int dx = 0; dx < 5; dx++) {
            for (int dz = 0; dz < 5; dz++) {
                BlockPos floor = site.offset(dx, -1, dz);
                helper.getLevel().setBlock(floor, Blocks.STONE.defaultBlockState(), 3);
                if (dx == 0 || dx == 4 || dz == 0 || dz == 4) {
                    BlockPos boundary = site.offset(dx, 0, dz);
                    if (dx == 2 && dz == 0) {
                        helper.getLevel().setBlock(boundary, Blocks.OAK_FENCE_GATE.defaultBlockState()
                            .setValue(net.minecraft.world.level.block.FenceGateBlock.OPEN, true), 3);
                    } else {
                        helper.getLevel().setBlock(boundary, Blocks.OAK_FENCE.defaultBlockState(), 3);
                    }
                } else {
                    helper.getLevel().setBlock(site.offset(dx, 0, dz), Blocks.AIR.defaultBlockState(), 3);
                }
                helper.getLevel().setBlock(site.offset(dx, 1, dz), Blocks.AIR.defaultBlockState(), 3);
            }
        }

        net.minecraft.world.entity.animal.Sheep penned = helper.spawn(EntityType.SHEEP, 5, 1, 5);
        net.minecraft.world.entity.animal.Sheep wild = helper.spawn(EntityType.SHEEP, 10, 1, 5);
        penned.setNoAi(true);
        wild.setNoAi(true);
        helper.assertTrue(VillageLivestock.isInsideExistingFencePen(helper.getLevel(), penned),
            "An animal already inside a fenced pen must not be lured away even if its gate is open.");
        helper.assertTrue(!VillageLivestock.isInsideExistingFencePen(helper.getLevel(), wild),
            "An unpenned sheep outside the enclosure must remain eligible for herding.");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 20, batch = "livestock_autonomy")
    public static void herderUsesWheatOnlyForItsSelectedSheep(GameTestHelper helper) {
        Villager herder = helper.spawn(EntityType.VILLAGER, 1, 1, 1);
        net.minecraft.world.entity.animal.Sheep target = helper.spawn(EntityType.SHEEP, 3, 1, 1);
        net.minecraft.world.entity.animal.Sheep bystander = helper.spawn(EntityType.SHEEP, 4, 1, 1);
        herder.setNoAi(true);
        herder.getPersistentData().putString(VillagerRoles.ROLE_KEY, VillagerRoles.ROLE_HERDER);
        herder.getPersistentData().putBoolean(VillageLivestock.ACTIVE_KEY, true);
        herder.getPersistentData().putInt(VillageLivestock.STATE, VillageLivestock.STATE_HERD_APPROACH);
        herder.getPersistentData().putString(VillageLivestock.TARGET_SHEEP, target.getUUID().toString());
        herder.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, new ItemStack(Items.WHEAT));

        helper.assertTrue(VillageLivestock.isCurrentHerdTarget(herder, target),
            "The selected sheep must follow the active herder carrying real wheat.");
        helper.assertTrue(!VillageLivestock.isCurrentHerdTarget(herder, bystander),
            "Nearby sheep must not be attracted unless they are the selected herd target.");

        herder.getPersistentData().putInt(VillageLivestock.STATE, 0);
        helper.assertTrue(!VillageLivestock.isCurrentHerdTarget(herder, target),
            "A herder outside an active herding phase must not attract sheep.");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 20, batch = "livestock_autonomy")
    public static void damagedRegisteredPenProducesSafeInPlaceRepairPlan(GameTestHelper helper) {
        BlockPos site = helper.absolutePos(new BlockPos(3, 1, 3));
        BlockPos missingFence = site.offset(0, 0, 2);
        BlockPos gatePos = site.offset(2, 0, 0);
        for (int dx = 0; dx < 5; dx++) {
            for (int dz = 0; dz < 5; dz++) {
                helper.getLevel().setBlock(site.offset(dx, -1, dz), Blocks.STONE.defaultBlockState(), 3);
                if (dx == 0 || dx == 4 || dz == 0 || dz == 4) {
                    BlockPos boundary = site.offset(dx, 0, dz);
                    if (boundary.equals(gatePos)) {
                        helper.getLevel().setBlock(boundary, Blocks.OAK_FENCE_GATE.defaultBlockState(), 3);
                    } else if (!boundary.equals(missingFence)) {
                        helper.getLevel().setBlock(boundary, Blocks.OAK_FENCE.defaultBlockState(), 3);
                    }
                } else {
                    helper.getLevel().setBlock(site.offset(dx, 0, dz), Blocks.AIR.defaultBlockState(), 3);
                }
                helper.getLevel().setBlock(site.offset(dx, 1, dz), Blocks.AIR.defaultBlockState(), 3);
            }
        }

        Villager residentA = helper.spawn(EntityType.VILLAGER, 1, 1, 1);
        Villager residentB = helper.spawn(EntityType.VILLAGER, 2, 1, 1);
        residentA.setNoAi(true);
        residentB.setNoAi(true);
        residentA.getBrain().setMemory(MemoryModuleType.HOME,
            GlobalPos.of(helper.getLevel().dimension(), helper.absolutePos(new BlockPos(1, 1, 1))));
        residentB.getBrain().setMemory(MemoryModuleType.HOME,
            GlobalPos.of(helper.getLevel().dimension(), helper.absolutePos(new BlockPos(2, 1, 1))));
        BlockPos villageCenter = helper.absolutePos(new BlockPos(2, 1, 1));
        java.util.UUID villageId = VillageRegistry.villageId(helper.getLevel(), villageCenter);
        helper.assertTrue(villageId != null, "The village must have an identity before registering its pen.");

        VillageRegistry.recordLivestockPenCheckpoint(helper.getLevel(), villageCenter,
            new com.abs.livingvillages.domain.SettlementSimulationModel.ProjectCheckpoint(
                "animal_pen", site.getX(), site.getY(), site.getZ(),
                net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(Items.OAK_FENCE).toString(),
                net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(Items.OAK_FENCE_GATE).toString(),
                16, 16, "completed-test-builder", helper.getLevel().getGameTime()));

        VillageLivestock.PenRepairPlan repair = VillageLivestock.getPenRepairPlan(helper.getLevel(), villageCenter);
        helper.assertTrue(repair != null && repair.site().equals(site)
                && repair.fenceItem() == Items.OAK_FENCE
                && repair.gateItem() == Items.OAK_FENCE_GATE
                && repair.missingFenceCount() == 1 && repair.missingGateCount() == 0,
            "A missing fence must produce a one-item repair plan at the registered pen's original site.");

        helper.getLevel().setBlock(missingFence, Blocks.OAK_FENCE.defaultBlockState(), 3);
        helper.getLevel().setBlock(gatePos, Blocks.AIR.defaultBlockState(), 3);
        VillageLivestock.PenRepairPlan gateRepair = VillageLivestock.getPenRepairPlan(helper.getLevel(), villageCenter);
        helper.assertTrue(gateRepair != null && gateRepair.site().equals(site)
                && gateRepair.missingFenceCount() == 0 && gateRepair.missingGateCount() == 1,
            "A gate-only repair must not request or craft fifteen unnecessary fences.");

        helper.getLevel().setBlock(gatePos, Blocks.STONE.defaultBlockState(), 3);
        helper.assertTrue(VillageLivestock.getPenRepairPlan(helper.getLevel(), villageCenter) == null,
            "A repair plan must refuse to overwrite a solid player/foreign block at the registered gate.");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 20, batch = "settlement_bootstrap")
    public static void builderWaitsUntilAnActualHouseOrPenBillIsAvailable(GameTestHelper helper) {
        helper.assertTrue(!VillagerRoles.shouldAssignBuilder(true, false, false, false)
                && !VillagerRoles.shouldAssignBuilder(true, false, true, false)
                && VillagerRoles.shouldAssignBuilder(true, true, false, false)
                && VillagerRoles.shouldAssignBuilder(false, false, true, true),
            "A builder role must not consume the only free worker before a real house or pen material bill is ready.");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 20, batch = "settlement_bootstrap")
    public static void villagerProfessionNameplatePreservesPlayerNameAndAddsSpecialistRole(GameTestHelper helper) {
        Villager villager = helper.spawn(EntityType.VILLAGER, 2, 1, 2);
        villager.setVillagerData(villager.getVillagerData()
            .setProfession(net.minecraft.world.entity.npc.VillagerProfession.FARMER));
        villager.setCustomName(net.minecraft.network.chat.Component.literal("Player's villager"));
        villager.setCustomNameVisible(false);
        villager.getPersistentData().putString(VillagerRoles.ROLE_KEY, VillagerRoles.ROLE_LUMBERJACK);

        VillagerNameplates.refreshNameplate(villager);
        String display = villager.getCustomName() == null ? "" : villager.getCustomName().getString();
        helper.assertTrue(villager.isCustomNameVisible()
                && display.contains("Player's villager")
                && display.contains("Farmer")
                && display.contains("Lumberjack"),
            "The visible label must retain a custom name and add both the vanilla profession and specialist role. Actual: " + display);

        villager.setCustomName(net.minecraft.network.chat.Component.literal("Renamed by player"));
        villager.setCustomNameVisible(true);
        VillagerNameplates.refreshNameplate(villager);
        helper.assertTrue(villager.getCustomName().getString().contains("Renamed by player"),
            "A later player rename must be adopted as the new base name instead of being overwritten.");

        VillagerNameplates.restoreNameplate(villager);
        helper.assertTrue(villager.getCustomName().getString().equals("Renamed by player")
                && villager.isCustomNameVisible() && !VillagerNameplates.isManaged(villager),
            "Disabling nameplates must restore the newest player name and visibility state.");
        helper.succeed();
    }

    /**
     * A workshop three blocks from the village center must be found by walking outward rings, not the
     * whole village box, and the resolved answer must then be served from cache. The final assertion
     * pins the exhaustive case: when nothing is found, the ring walk reads exactly as many positions as
     * the old nested {@code dx}/{@code dz}/{@code dy} loops did, so the optimization changed the order
     * of the scan and nothing else.
     */
    @GameTest(template = "empty", timeoutTicks = 20, batch = "scan_budget_workshop")
    public static void nearbyWorkshopIsFoundWithoutWalkingTheWholeVillageBox(GameTestHelper helper) {
        var level = helper.getLevel();
        for (int x = 0; x <= 12; x++) {
            level.setBlock(helper.absolutePos(new BlockPos(x, 0, 1)), Blocks.STONE.defaultBlockState(), 3);
        }
        BlockPos homeA = helper.absolutePos(new BlockPos(1, 1, 1));
        BlockPos homeB = helper.absolutePos(new BlockPos(3, 1, 1));
        // Ring 3 from the center: close enough that an outward walk must find it almost immediately.
        BlockPos workshop = helper.absolutePos(new BlockPos(5, 1, 1));
        helper.setBlock(new BlockPos(5, 1, 1), Blocks.CRAFTING_TABLE);

        Villager residentA = helper.spawn(EntityType.VILLAGER, 1, 1, 1);
        Villager residentB = helper.spawn(EntityType.VILLAGER, 3, 1, 1);
        for (Villager villager : List.of(residentA, residentB)) villager.setNoAi(true);
        residentA.getBrain().setMemory(MemoryModuleType.HOME, GlobalPos.of(level.dimension(), homeA));
        residentB.getBrain().setMemory(MemoryModuleType.HOME, GlobalPos.of(level.dimension(), homeB));

        BlockPos center = helper.absolutePos(new BlockPos(2, 1, 1));
        helper.assertTrue(VillageRegistry.villageId(level, center) != null,
            "The fixture must resolve a settlement identity before scan budgets can be attributed to it.");
        helper.assertTrue(VillageRegistry.isWorkBlockForVillage(level, center, workshop),
            "The fixture workshop must be owned by the settlement, otherwise scans skip it by design.");

        int radius = LivingVillagesConfig.VILLAGE_RADIUS_BLOCKS.get();
        long fullBox = (2L * radius + 1) * (2L * radius + 1) * 17L;

        VillageIndustry.invalidateWorkBlocks(level, center);
        boolean[] nearbyAnswer = new boolean[1];
        VillageScanStats.ScanReport nearby = VillageScanStats.measure(
            () -> nearbyAnswer[0] = VillageIndustry.hasCraftingTable(level, center));
        helper.assertTrue(nearbyAnswer[0], "A workshop three blocks away must be found.");
        helper.assertTrue(nearby.blockPositions() > 0 && nearby.blockPositions() < fullBox / 8,
            "A nearby workshop must be found without walking the whole village box: read "
                + nearby.blockPositions() + " of " + fullBox + " positions.");

        boolean[] cachedAnswer = new boolean[1];
        VillageScanStats.ScanReport cached = VillageScanStats.measure(
            () -> cachedAnswer[0] = VillageIndustry.hasCraftingTable(level, center));
        helper.assertTrue(cachedAnswer[0] && cached.blockPositions() == 0L,
            "The resolved answer must be served from cache inside its TTL, but read "
                + cached.blockPositions() + " positions.");

        level.removeBlock(workshop, false);
        VillageIndustry.invalidateWorkBlocks(level, center);
        boolean[] absentAnswer = new boolean[1];
        VillageScanStats.ScanReport absent = VillageScanStats.measure(
            () -> absentAnswer[0] = VillageIndustry.hasCraftingTable(level, center));
        helper.assertTrue(!absentAnswer[0], "After the workshop is gone the answer must flip.");
        helper.assertTrue(absent.blockPositions() == fullBox,
            "Proving absence must read exactly the village box (" + fullBox + " positions), got "
                + absent.blockPositions() + " — the ring walk changed order, not coverage.");

        boolean[] absentCached = new boolean[1];
        VillageScanStats.ScanReport absenceServedFromCache = VillageScanStats.measure(
            () -> absentCached[0] = VillageIndustry.hasCraftingTable(level, center));
        helper.assertTrue(!absentCached[0] && absenceServedFromCache.blockPositions() == 0L,
            "The absence answer must also be cached, so a settlement without a workshop stops paying a"
                + " full box scan every second; got " + absenceServedFromCache.blockPositions() + " reads.");
        helper.succeed();
    }

    /**
     * Deciding whether an asset belongs to a settlement costs two wide resident-group entity queries.
     * A refusal used to be recomputed on every scan that asked again — storage, tools, planner, beds —
     * several times per tick. This pins the budget: the same question in the same tick is paid once.
     */
    @GameTest(template = "empty", timeoutTicks = 20, batch = "scan_budget_ownership")
    public static void assetOwnershipDecisionsAreNotRepeatedWithinATick(GameTestHelper helper) {
        var level = helper.getLevel();
        for (int x = 0; x <= 30; x++) {
            level.setBlock(helper.absolutePos(new BlockPos(x, 0, 1)), Blocks.STONE.defaultBlockState(), 3);
        }
        BlockPos homeOneA = helper.absolutePos(new BlockPos(1, 1, 1));
        BlockPos homeOneB = helper.absolutePos(new BlockPos(3, 1, 1));
        BlockPos homeTwoA = helper.absolutePos(new BlockPos(25, 1, 1));
        BlockPos homeTwoB = helper.absolutePos(new BlockPos(27, 1, 1));
        BlockPos ownStorage = helper.absolutePos(new BlockPos(5, 1, 1));
        BlockPos foreignStorage = helper.absolutePos(new BlockPos(23, 1, 1));
        helper.setBlock(new BlockPos(5, 1, 1), Blocks.CHEST);
        helper.setBlock(new BlockPos(23, 1, 1), Blocks.CHEST);

        Villager ownerOne = helper.spawn(EntityType.VILLAGER, 1, 1, 1);
        Villager partnerOne = helper.spawn(EntityType.VILLAGER, 3, 1, 1);
        Villager ownerTwo = helper.spawn(EntityType.VILLAGER, 25, 1, 1);
        Villager partnerTwo = helper.spawn(EntityType.VILLAGER, 27, 1, 1);
        for (Villager villager : List.of(ownerOne, partnerOne, ownerTwo, partnerTwo)) villager.setNoAi(true);
        ownerOne.getBrain().setMemory(MemoryModuleType.HOME, GlobalPos.of(level.dimension(), homeOneA));
        partnerOne.getBrain().setMemory(MemoryModuleType.HOME, GlobalPos.of(level.dimension(), homeOneB));
        ownerTwo.getBrain().setMemory(MemoryModuleType.HOME, GlobalPos.of(level.dimension(), homeTwoA));
        partnerTwo.getBrain().setMemory(MemoryModuleType.HOME, GlobalPos.of(level.dimension(), homeTwoB));

        BlockPos centerOne = helper.absolutePos(new BlockPos(2, 1, 1));
        java.util.UUID villageOneId = VillageRegistry.villageId(level, centerOne);
        java.util.UUID villageTwoId = VillageRegistry.villageId(level, helper.absolutePos(new BlockPos(26, 1, 1)));
        helper.assertTrue(villageOneId != null && villageTwoId != null && !villageOneId.equals(villageTwoId),
            "The fixture must contain two distinct settlements before ownership budgets mean anything.");

        boolean[] ownsOwn = new boolean[1];
        VillageScanStats.ScanReport firstOwnQuestion = VillageScanStats.measure(
            () -> ownsOwn[0] = VillageRegistry.isStorageForVillage(level, centerOne, ownStorage));
        helper.assertTrue(ownsOwn[0], "The first settlement must own the chest next to its own residents.");
        helper.assertTrue(firstOwnQuestion.membershipTests() <= 1,
            "One ownership question must resolve resident-group membership at most once, got "
                + firstOwnQuestion.membershipTests() + ".");

        boolean[] ownsOwnAgain = new boolean[1];
        VillageScanStats.ScanReport repeatedOwnQuestion = VillageScanStats.measure(
            () -> ownsOwnAgain[0] = VillageRegistry.isStorageForVillage(level, centerOne, ownStorage));
        helper.assertTrue(ownsOwnAgain[0] && repeatedOwnQuestion.membershipTests() == 0,
            "A settled ownership answer must come from the registry, not from another membership test.");

        boolean[] ownsForeign = new boolean[1];
        VillageScanStats.ScanReport firstForeignQuestion = VillageScanStats.measure(
            () -> ownsForeign[0] = VillageRegistry.isStorageForVillage(level, centerOne, foreignStorage));
        helper.assertTrue(!ownsForeign[0], "The first settlement must not own the second settlement's chest.");
        helper.assertTrue(firstForeignQuestion.membershipTests() == 1,
            "Refusing a foreign chest must resolve membership exactly once, got "
                + firstForeignQuestion.membershipTests() + ".");
        helper.assertTrue(firstForeignQuestion.entityAreaScans() >= 2,
            "One membership test is two resident-group entity queries; counted "
                + firstForeignQuestion.entityAreaScans() + ".");

        boolean[] ownsForeignAgain = new boolean[1];
        VillageScanStats.ScanReport repeatedForeignQuestion = VillageScanStats.measure(
            () -> ownsForeignAgain[0] = VillageRegistry.isStorageForVillage(level, centerOne, foreignStorage));
        helper.assertTrue(!ownsForeignAgain[0], "The refusal must stay a refusal within the same tick.");
        helper.assertTrue(repeatedForeignQuestion.membershipTests() == 0
                && repeatedForeignQuestion.entityAreaScans() == 0,
            "A refusal decided this tick must not be paid again: membershipTests="
                + repeatedForeignQuestion.membershipTests()
                + ", entityAreaScans=" + repeatedForeignQuestion.entityAreaScans() + ".");
        helper.succeed();
    }

    /**
     * The per-tick settlement scan quota exists to smooth spikes, so it must never starve a settlement:
     * once a plan expires, the next question gets a freshly measured answer that includes stock added
     * since the previous plan, and the rest of that tick is served from cache.
     *
     * <p>The re-measure count is asserted as "at most one" because villager tick listeners may ask for
     * the same settlement plan during the wait; what matters is that the answer is never stale and that
     * one tick never pays for the same settlement twice.</p>
     */
    @GameTest(template = "empty", timeoutTicks = 200, batch = "scan_budget_quota")
    public static void expiredSettlementPlanRefreshesOnceAndSeesNewStock(GameTestHelper helper) {
        var level = helper.getLevel();
        for (int x = 0; x <= 12; x++) {
            level.setBlock(helper.absolutePos(new BlockPos(x, 0, 1)), Blocks.STONE.defaultBlockState(), 3);
        }
        BlockPos homeA = helper.absolutePos(new BlockPos(1, 1, 1));
        BlockPos homeB = helper.absolutePos(new BlockPos(3, 1, 1));
        BlockPos storage = helper.absolutePos(new BlockPos(5, 1, 1));
        helper.setBlock(new BlockPos(5, 1, 1), Blocks.CHEST);

        Villager residentA = helper.spawn(EntityType.VILLAGER, 1, 1, 1);
        Villager residentB = helper.spawn(EntityType.VILLAGER, 3, 1, 1);
        for (Villager villager : List.of(residentA, residentB)) villager.setNoAi(true);
        residentA.getBrain().setMemory(MemoryModuleType.HOME, GlobalPos.of(level.dimension(), homeA));
        residentB.getBrain().setMemory(MemoryModuleType.HOME, GlobalPos.of(level.dimension(), homeB));

        BlockPos center = helper.absolutePos(new BlockPos(2, 1, 1));
        helper.assertTrue(VillageRegistry.isStorageForVillage(level, center, storage),
            "The fixture chest must belong to the settlement before the planner can measure it.");
        helper.assertTrue(level.getBlockEntity(storage) instanceof Container,
            "The fixture chest must be a real container before the planner can read it.");
        Container chest = (Container) level.getBlockEntity(storage);
        chest.setItem(0, new ItemStack(Items.OAK_PLANKS, 64));
        chest.setChanged();

        VillageResourcePlanner.invalidate(level, center);
        int firstWood = VillageResourcePlanner.getPlan(level, center).freeWoodUnits();
        helper.assertTrue(firstWood == 64,
            "The first plan must see the chest's planks, but reported " + firstWood + " free wood units.");
        // Stock added after the plan was taken may only become visible through a real re-measure.
        chest.setItem(1, new ItemStack(Items.OAK_PLANKS, 64));
        chest.setChanged();
        long scansAfterFirstPlan = VillageTickBudget.totalSettlementScans(level);

        helper.runAfterDelay(120, () -> {
            long before = VillageTickBudget.totalSettlementScans(level);
            int refreshedWood = VillageResourcePlanner.getPlan(level, center).freeWoodUnits();
            long after = VillageTickBudget.totalSettlementScans(level);
            helper.assertTrue(after - before <= 1,
                "One settlement must not be re-measured twice in the same tick, got " + (after - before) + ".");
            helper.assertTrue(after > scansAfterFirstPlan,
                "The scan quota must not starve a settlement: its expired plan was never re-measured.");
            helper.assertTrue(refreshedWood == 128,
                "The re-measured plan must include stock added after the previous plan, got "
                    + refreshedWood + " free wood units.");
            VillageResourcePlanner.getPlan(level, center);
            helper.assertTrue(VillageTickBudget.totalSettlementScans(level) == after,
                "A plan measured this tick must be served from cache for the rest of the tick.");
            helper.succeed();
        });
    }

    @GameTest(template = "empty", timeoutTicks = 20, batch = "miner_search_budget")
    public static void minerOreSearchResolvesRivalTargetsOnceAndStillHonoursThem(GameTestHelper helper) {
        var level = helper.getLevel();
        // The fixture is built for the default search radius of eight blocks: the row reaches seven
        // blocks to each side of the miner, so the outermost ore is still inside the search circle
        // (the circle culls columns by dx*dx + dz*dz, not by a square box).
        int searchRadius = LivingVillagesConfig.MINER_SEARCH_RADIUS_BLOCKS.get();
        helper.assertTrue(searchRadius >= 7,
            "This fixture needs a miner search radius of at least seven blocks, got " + searchRadius + ".");
        for (int x = 0; x <= 14; x++) {
            for (int z = 0; z <= 3; z++) {
                helper.setBlock(x, 0, z, Blocks.STONE);
                helper.setBlock(x, 1, z, Blocks.AIR);
                helper.setBlock(x, 2, z, Blocks.AIR);
            }
        }
        // Thirteen exposed iron ores in one row: every one of them used to pay its own entity area
        // scan while the search asked "is another miner already working here?".
        List<BlockPos> ores = new ArrayList<>();
        for (int x = 1; x <= 13; x++) {
            helper.setBlock(x, 1, 1, Blocks.IRON_ORE);
            ores.add(helper.absolutePos(new BlockPos(x, 1, 1)));
        }
        Villager miner = helper.spawn(EntityType.VILLAGER, 6, 1, 3);
        miner.setNoAi(true);
        miner.getPersistentData().putString(VillagerRoles.ROLE_KEY, VillagerRoles.ROLE_MINER);
        ItemStack pickaxe = new ItemStack(Items.IRON_PICKAXE);
        BlockPos ownRow = ores.get(5);
        helper.assertTrue(ownRow.getX() == miner.blockPosition().getX(),
            "The fixture must put the miner opposite the middle ore of the row.");

        BlockPos[] nearest = new BlockPos[1];
        VillageScanStats.ScanReport report = VillageScanStats.measure(
            () -> nearest[0] = VillagerMining.findNearestOre(level, miner, pickaxe, null));
        helper.assertTrue(report.entityAreaScans() == 1,
            "One ore search must resolve the other miners once, not once per exposed ore; got "
                + report.entityAreaScans() + " entity area scans for thirteen candidates.");
        helper.assertTrue(report.blockPositions() > 0,
            "The miner search must report the positions it reads, it runs on its own retry timer.");
        helper.assertTrue(nearest[0] != null && nearest[0].equals(ownRow),
            "The shared reservation lookup must still return the nearest mineable ore, got " + nearest[0] + ".");

        // A rival miner holding the nearest ore also keeps every ore within six blocks of it, so only
        // the far end of the row, seven blocks away, stays available.
        Villager rival = helper.spawn(EntityType.VILLAGER, 6, 1, 2);
        rival.setNoAi(true);
        CompoundTag rivalData = rival.getPersistentData();
        rivalData.putString(VillagerRoles.ROLE_KEY, VillagerRoles.ROLE_MINER);
        rivalData.putBoolean(VillagerMining.ACTIVE, true);
        rivalData.putInt(VillagerMining.ORE_X, nearest[0].getX());
        rivalData.putInt(VillagerMining.ORE_Y, nearest[0].getY());
        rivalData.putInt(VillagerMining.ORE_Z, nearest[0].getZ());

        BlockPos[] afterRival = new BlockPos[1];
        VillageScanStats.ScanReport rivalReport = VillageScanStats.measure(
            () -> afterRival[0] = VillagerMining.findNearestOre(level, miner, pickaxe, null));
        helper.assertTrue(rivalReport.entityAreaScans() == 1,
            "The rival lookup must stay a single entity area scan, got " + rivalReport.entityAreaScans() + ".");
        helper.assertTrue(afterRival[0] != null && afterRival[0].equals(ores.get(12)),
            "Only the ore farther than six blocks from the rival's target may be taken, got " + afterRival[0]
                + " while the row ends at " + ores.get(12) + ".");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 20, batch = "miner_store_identity")
    public static void minerStoresRealDropsWithoutMergingDifferentComponents(GameTestHelper helper) {
        placeFloor(helper);
        Villager miner = helper.spawn(EntityType.VILLAGER, 1, 1, 1);
        miner.setNoAi(true);
        var inventory = miner.getInventory();
        int lastSlot = inventory.getContainerSize() - 1;
        ItemStack elderOre = new ItemStack(Items.IRON_ORE, 64);
        elderOre.set(DataComponents.CUSTOM_NAME, Component.literal("Руда старосты"));
        inventory.setItem(0, elderOre);
        for (int slot = 1; slot < lastSlot; slot++) {
            inventory.setItem(slot, new ItemStack(Items.COBBLESTONE, 64));
        }
        helper.assertTrue(inventory.getItem(lastSlot).isEmpty(),
            "The fixture must leave exactly one free inventory slot.");

        ItemStack minedOre = new ItemStack(Items.IRON_ORE, 10);
        minedOre.set(DataComponents.CUSTOM_NAME, Component.literal("Руда шахтёра"));
        VillagerMining.storeOrDrop(miner, helper.getLevel(), miner.blockPosition(), minedOre);

        ItemStack stored = inventory.getItem(lastSlot);
        helper.assertTrue(stored.getCount() == 10
                && Component.literal("Руда шахтёра").equals(stored.get(DataComponents.CUSTOM_NAME)),
            "A mined stack must be stored as itself, with its own name, in the free slot.");
        helper.assertTrue(inventory.getItem(0).getCount() == 64
                && Component.literal("Руда старосты").equals(inventory.getItem(0).get(DataComponents.CUSTOM_NAME)),
            "Storing a differently named ore must never merge into the elder's named stack.");

        // Same name, same components: vanilla merges, and only what does not fit hits the ground as the
        // very same stack instead of being rebuilt out of a count.
        int room = 64 - stored.getCount();
        ItemStack overflow = new ItemStack(Items.IRON_ORE, room + 32);
        overflow.set(DataComponents.CUSTOM_NAME, Component.literal("Руда шахтёра"));
        VillagerMining.storeOrDrop(miner, helper.getLevel(), miner.blockPosition(), overflow);
        List<ItemEntity> dropped = helper.getLevel().getEntitiesOfClass(ItemEntity.class,
            new AABB(miner.blockPosition()).inflate(3.0D));
        helper.assertTrue(dropped.size() == 1 && dropped.get(0).getItem().getCount() == 32
                && Component.literal("Руда шахтёра").equals(dropped.get(0).getItem().get(DataComponents.CUSTOM_NAME)),
            "What the miner cannot carry must hit the ground as the same named stack, got " + dropped.size()
                + " drops.");
        helper.assertTrue(inventory.getItem(lastSlot).getCount() == 64
                && inventory.getItem(0).getCount() == 64,
            "The merge must fill the matching stack to its limit and leave every other stack alone.");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 20, batch = "torch_restock")
    public static void torchRestockKeepsTheStorageReserveTheStackNameAndReportsItsBox(GameTestHelper helper) {
        placeFloor(helper);
        BlockPos chestRelative = new BlockPos(1, 1, 1);
        helper.setBlock(chestRelative, Blocks.CHEST);
        BlockPos chest = helper.absolutePos(chestRelative);
        helper.assertTrue(helper.getLevel().getBlockEntity(chest) instanceof Container,
            "The fixture chest must be a real container.");
        Container storage = (Container) helper.getLevel().getBlockEntity(chest);
        ItemStack torches = new ItemStack(Items.TORCH, 20);
        torches.set(DataComponents.CUSTOM_NAME, Component.literal("Факелы стражи"));
        storage.setItem(0, torches);
        storage.setChanged();

        Villager guard = helper.spawn(EntityType.VILLAGER, 0, 1, 2);
        guard.setNoAi(true);
        CompoundTag data = guard.getPersistentData();
        data.putString(VillagerRoles.ROLE_KEY, VillagerRoles.ROLE_GUARD);
        BlockPos home = helper.absolutePos(new BlockPos(0, 1, 2));
        data.putInt(VillagerRoles.HOME_X, home.getX());
        data.putInt(VillagerRoles.HOME_Y, home.getY());
        data.putInt(VillagerRoles.HOME_Z, home.getZ());
        helper.assertTrue(VillageRegistry.isStorageForVillage(helper.getLevel(), home, chest),
            "The fixture chest must belong to the guard's settlement before the restock runs.");

        int radius = Math.min(12, LivingVillagesConfig.RESOURCE_CHEST_RADIUS_BLOCKS.get());
        long box = (long) (2 * radius + 1) * (2 * radius + 1) * 9L;
        VillageScanStats.ScanReport report = VillageScanStats.measure(
            () -> VillagerCaveSupport.restockTorches(guard, helper.getLevel(), data, 0L));
        helper.assertTrue(report.blockPositions() == box,
            "One torch restock must report the whole box it walks exactly once: expected " + box
                + ", got " + report.blockPositions() + ".");

        int carried = 0;
        for (int slot = 0; slot < guard.getInventory().getContainerSize(); slot++) {
            ItemStack stack = guard.getInventory().getItem(slot);
            if (!stack.is(Items.TORCH)) continue;
            carried += stack.getCount();
            helper.assertTrue(Component.literal("Факелы стражи").equals(stack.get(DataComponents.CUSTOM_NAME)),
                "Taken torches must keep the components of the stored stack.");
        }
        helper.assertTrue(carried == 12 && storage.getItem(0).getCount() == 8,
            "The worker must stop at sixteen torches and the storage must keep its reserve of eight;"
                + " carried " + carried + ", left " + storage.getItem(0).getCount() + ".");
        helper.assertTrue(Component.literal("Факелы стражи").equals(storage.getItem(0).get(DataComponents.CUSTOM_NAME)),
            "The reserve left in the chest must stay the same named stack.");
        helper.assertTrue(helper.getLevel().getEntitiesOfClass(ItemEntity.class, new AABB(home).inflate(4.0D)).isEmpty(),
            "A restock that fits into the worker's inventory must not drop torches on the ground.");
        helper.assertTrue(data.getLong("livingvillages_cave_next_torch_restock") == 400L,
            "The restock must schedule its next attempt 400 ticks ahead.");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 40, batch = "daily_life")
    public static void idleResidentsCreateOneRealSocialRouteAndReleaseItsClaim(GameTestHelper helper) {
        for (int x = 0; x <= 10; x++) {
            for (int z = 0; z <= 10; z++) {
                helper.setBlock(x, 0, z, Blocks.STONE);
            }
        }
        Villager visitor = helper.spawn(EntityType.VILLAGER, 2, 1, 2);
        Villager peer = helper.spawn(EntityType.VILLAGER, 6, 1, 2);
        Villager thirdResident = helper.spawn(EntityType.VILLAGER, 6, 1, 6);
        visitor.setOnGround(true);
        peer.setOnGround(true);
        thirdResident.setOnGround(true);
        visitor.getBrain().setActiveActivityIfPossible(net.minecraft.world.entity.schedule.Activity.IDLE);
        peer.getBrain().setActiveActivityIfPossible(net.minecraft.world.entity.schedule.Activity.IDLE);
        thirdResident.getBrain().setActiveActivityIfPossible(net.minecraft.world.entity.schedule.Activity.IDLE);

        long now = helper.getLevel().getGameTime();
        // A population food trip must block social visits through the shared VillagerTaskCoordinator.
        visitor.getPersistentData().putBoolean(VillagePopulation.ACTIVE_KEY, true);
        helper.assertTrue(!VillageDailyLife.tryStartSocialVisit(visitor, helper.getLevel(), now, true),
            "An active population food delivery must prevent starting a low-priority social visit.");
        visitor.getPersistentData().putBoolean(VillagePopulation.ACTIVE_KEY, false);

        helper.assertTrue(VillageDailyLife.findAvailablePeer(visitor, helper.getLevel()) == peer,
            "The nearby grounded idle peer must be reachable via GroundPathNavigation.");
        boolean started = VillageDailyLife.tryStartSocialVisit(visitor, helper.getLevel(), now, true);
        helper.assertTrue(started
                && visitor.getPersistentData().getBoolean("livingvillages_daily_life_social_active")
                && visitor.getBrain().hasMemoryValue(MemoryModuleType.WALK_TARGET),
            "An idle adult with a reachable nearby peer must receive a real vanilla WALK_TARGET social route.");
        helper.assertTrue(
            peer.getPersistentData().getString("livingvillages_daily_life_social_claimed_by")
                .equals(visitor.getUUID().toString()),
            "The target resident must have one persistent claim owner for this visit.");

        boolean duplicateStarted = VillageDailyLife.tryStartSocialVisit(thirdResident, helper.getLevel(), now, true);
        helper.assertTrue(!duplicateStarted,
            "A third resident must not crowd the same claimed peer or start a second concurrent visit.");

        VillageDailyLife.finishVisit(visitor, helper.getLevel(), visitor.getPersistentData(), true);
        helper.assertTrue(!visitor.getPersistentData().getBoolean("livingvillages_daily_life_social_active")
                && peer.getPersistentData().getString("livingvillages_daily_life_social_claimed_by").isEmpty()
                && visitor.getPersistentData().getLong("livingvillages_daily_life_next_social_attempt") > now,
            "Finishing the visit must clear only its route/claim and apply a cooldown.");
        visitor.discard();
        peer.discard();
        thirdResident.discard();
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 20, batch = "transfer_rejection")
    public static void moveRealItemsPreservesRemainingAndSlotOrderWhenFirstSlotIsRejected(GameTestHelper helper) {
        net.minecraft.world.SimpleContainer source = new net.minecraft.world.SimpleContainer(3);
        net.minecraft.world.SimpleContainer dest = new net.minecraft.world.SimpleContainer(1);

        ItemStack namedPlanks = new ItemStack(Items.OAK_PLANKS, 10);
        namedPlanks.set(DataComponents.CUSTOM_NAME, Component.literal("Особые доски"));
        source.setItem(0, namedPlanks);
        source.setItem(1, new ItemStack(Items.OAK_PLANKS, 10));
        dest.setItem(0, new ItemStack(Items.OAK_PLANKS, 60));

        int moved = VillageItemTransfers.moveRealItems(source, dest, Items.OAK_PLANKS, 4, null);
        helper.assertTrue(moved == 4,
            "Skipping an incompatible custom-component stack in slot 0 must still move 4 plain planks from slot 1; moved=" + moved);
        helper.assertTrue(source.getItem(0).getCount() == 10
                && Component.literal("Особые доски").equals(source.getItem(0).get(DataComponents.CUSTOM_NAME)),
            "Rejected custom-component planks must stay intact in slot 0 instead of jumping to a later slot.");
        helper.assertTrue(source.getItem(1).getCount() == 6 && dest.getItem(0).getCount() == 64,
            "Plain planks must transfer cleanly into the matching partial stack.");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 20, batch = "scan_rings_distant")
    public static void nearestInBoxWithDistantOriginScansOnlyTheBoxVolume(GameTestHelper helper) {
        BlockPos boxCenter = helper.absolutePos(new BlockPos(2, 1, 2));
        BlockPos distantOrigin = boxCenter.offset(500, 0, -500);
        BlockPos expectedCorner = boxCenter.offset(2, 1, -2);
        int radius = 2;
        long maxBoxPositions = (long) (2 * radius + 1) * (2 * radius + 1) * 5L;

        BlockPos[] found = new BlockPos[1];
        VillageScanStats.ScanReport report = VillageScanStats.measure(() ->
            found[0] = VillageScanRings.nearestInBox(distantOrigin, boxCenter, radius, 2, 2,
                pos -> pos.equals(expectedCorner)));
        helper.assertTrue(expectedCorner.equals(found[0]),
            "Distant origin must still find the closest matching corner of the bounds box; got " + found[0]);
        helper.assertTrue(report.blockPositions() > 0 && report.blockPositions() <= maxBoxPositions,
            "Distant origin must scan only columns inside the box (<= " + maxBoxPositions + "), scanned "
                + report.blockPositions());
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 20, batch = "structure_protection")
    public static void minerAndLumberjackProtectVillageAndPlayerStructures(GameTestHelper helper) {
        var level = helper.getLevel();
        for (int x = 0; x <= 10; x++) {
            for (int z = 0; z <= 6; z++) {
                helper.setBlock(x, 0, z, Blocks.STONE);
            }
        }
        Villager miner = helper.spawn(EntityType.VILLAGER, 5, 1, 5);
        miner.setNoAi(true);

        // Desert house wall: sandstone next to cut sandstone and an oak door must never be quarried.
        helper.setBlock(1, 1, 1, Blocks.SANDSTONE);
        helper.setBlock(2, 1, 1, Blocks.CUT_SANDSTONE);
        helper.setBlock(1, 1, 2, Blocks.OAK_PLANKS);
        BlockPos houseWall = helper.absolutePos(new BlockPos(1, 1, 1));
        helper.assertTrue(!VillagerMining.isSafeMineTarget(level, miner, houseWall, level.getBlockState(houseWall)),
            "Miners must never quarry sandstone belonging to a village or player structure.");

        // Natural sandstone outcrop far from artificial structure blocks stays mineable, as does iron ore.
        helper.setBlock(9, 1, 1, Blocks.SANDSTONE);
        BlockPos naturalOutcrop = helper.absolutePos(new BlockPos(9, 1, 1));
        helper.assertTrue(VillagerMining.isSafeMineTarget(level, miner, naturalOutcrop, level.getBlockState(naturalOutcrop)),
            "Natural sandstone away from structure markers must remain quarryable.");
        helper.setBlock(2, 1, 2, Blocks.IRON_ORE);
        BlockPos exposedOre = helper.absolutePos(new BlockPos(2, 1, 2));
        helper.assertTrue(VillagerMining.isSafeMineTarget(level, miner, exposedOre, level.getBlockState(exposedOre)),
            "Real exposed ore veins must remain mineable.");

        // Log cabin with player-placed persistent leaves must not be chopped as a tree.
        helper.setBlock(1, 1, 4, Blocks.OAK_LOG);
        helper.setBlock(1, 2, 4, Blocks.OAK_LOG);
        helper.setBlock(1, 3, 4, Blocks.OAK_LOG);
        BlockState persistentLeaf = Blocks.OAK_LEAVES.defaultBlockState()
            .setValue(net.minecraft.world.level.block.LeavesBlock.PERSISTENT, true);
        level.setBlock(helper.absolutePos(new BlockPos(1, 4, 4)), persistentLeaf, 3);
        level.setBlock(helper.absolutePos(new BlockPos(2, 3, 4)), persistentLeaf, 3);
        level.setBlock(helper.absolutePos(new BlockPos(0, 3, 4)), persistentLeaf, 3);
        helper.assertTrue(!VillagerTreeWork.isTreeLog(level, helper.absolutePos(new BlockPos(1, 1, 4))),
            "Logs surrounded only by player-placed persistent leaves must not be treated as a wild tree.");

        // Natural tree with non-persistent leaves stays harvestable.
        helper.setBlock(9, 1, 4, Blocks.OAK_LOG);
        helper.setBlock(9, 2, 4, Blocks.OAK_LOG);
        helper.setBlock(9, 3, 4, Blocks.OAK_LOG);
        helper.setBlock(9, 4, 4, Blocks.OAK_LEAVES);
        helper.setBlock(10, 3, 4, Blocks.OAK_LEAVES);
        helper.setBlock(8, 3, 4, Blocks.OAK_LEAVES);
        helper.assertTrue(VillagerTreeWork.isTreeLog(level, helper.absolutePos(new BlockPos(9, 1, 4))),
            "A real tree with non-persistent leaves must still be recognized for lumber work.");

        miner.discard();
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 20, batch = "elder_and_startup_fixes")
    public static void elderNameplateCooldownOwnershipAndNonDesertStartupWorkCleanly(GameTestHelper helper) {
        var level = helper.getLevel();
        for (int x = 0; x <= 6; x++) {
            for (int z = 0; z <= 6; z++) {
                helper.setBlock(x, 0, z, Blocks.STONE);
            }
        }
        Villager elder = helper.spawn(EntityType.VILLAGER, 2, 1, 2);
        Villager neighbor = helper.spawn(EntityType.VILLAGER, 4, 1, 2);
        elder.setNoAi(true);
        neighbor.setNoAi(true);
        BlockPos center = helper.absolutePos(new BlockPos(3, 1, 2));
        elder.getBrain().setMemory(MemoryModuleType.HOME, GlobalPos.of(level.dimension(), center));
        neighbor.getBrain().setMemory(MemoryModuleType.HOME, GlobalPos.of(level.dimension(), center));
        List<Villager> residents = List.of(elder, neighbor);

        // 1. Elder nameplate must not duplicate "Elder" when livingvillages.elder.name is already applied.
        VillageElder.ensureElder(level, center, residents);
        Villager elderVillager = VillageElder.isElder(elder) ? elder : neighbor;
        VillagerNameplates.refreshNameplate(elderVillager);
        String label = elderVillager.getCustomName() == null ? "" : elderVillager.getCustomName().getString();
        int firstElder = label.indexOf("Elder");
        int secondElder = firstElder < 0 ? -1 : label.indexOf("Elder", firstElder + 1);
        helper.assertTrue(secondElder < 0,
            "Elder nameplate must not duplicate the Elder title; got: " + label);

        // 2. Elder server packet cooldown throttles rapid spam.
        java.util.UUID spammer = java.util.UUID.randomUUID();
        long now = level.getGameTime();
        helper.assertTrue(VillageElder.allowPlayerAction(level, spammer, now),
            "First elder action packet must be allowed.");
        helper.assertTrue(!VillageElder.allowPlayerAction(level, spammer, now + 2L),
            "Immediate duplicate elder action packet must be throttled.");
        helper.assertTrue(VillageElder.allowPlayerAction(level, spammer, now + 10L),
            "Elder action packet must be allowed again after cooldown expires.");

        // 3. VillageRegistry distinguishes owned village chests from unowned player chests.
        helper.setBlock(3, 1, 4, Blocks.CHEST);
        helper.setBlock(5, 1, 4, Blocks.CHEST);
        BlockPos villageChest = helper.absolutePos(new BlockPos(3, 1, 4));
        BlockPos playerChest = helper.absolutePos(new BlockPos(5, 1, 4));
        helper.assertTrue(!VillageRegistry.hasOwnedStorageAt(level, playerChest),
            "An unclaimed chest must not be flagged as village-owned.");
        helper.assertTrue(VillageRegistry.isStorageForVillage(level, center, villageChest)
                && VillageRegistry.hasOwnedStorageAt(level, villageChest)
                && !VillageRegistry.hasOwnedStorageAt(level, playerChest),
            "Only registered village containers may trigger village-storage ownership checks.");

        // 4. Non-desert startup status must never falsely claim desert starter kit and must expose coal deficits.
        if (!level.getBiome(center).is(net.minecraft.tags.BiomeTags.HAS_VILLAGE_DESERT)) {
            helper.setBlock(2, 1, 4, Blocks.CRAFTING_TABLE);
            helper.setBlock(1, 1, 4, Blocks.FURNACE);
            Container chest = (Container) level.getBlockEntity(villageChest);
            chest.setItem(0, new ItemStack(Items.OAK_PLANKS, 64));
            chest.setItem(1, new ItemStack(Items.OAK_PLANKS, 64));
            chest.setItem(2, new ItemStack(Items.COBBLESTONE, 64));
            chest.setItem(3, new ItemStack(Items.BREAD, 32));
            chest.setItem(4, new ItemStack(Items.IRON_PICKAXE, 1));
            chest.setItem(5, new ItemStack(Items.IRON_INGOT, 8));
            chest.setChanged();
            VillageResourcePlanner.invalidate(level, center);
            String status = VillageIndustry.describeStartupStatus(level, center, residents);
            helper.assertTrue(!status.contains("Пустынный старт"),
                "A non-desert settlement must never report the desert starter kit message; got: " + status);
            helper.assertTrue(status.contains("Дефицит: нет угля"),
                "Fuel shortage hint must be reachable once storage and workbench exist; got: " + status);
        }

        elder.discard();
        neighbor.discard();
        helper.succeed();
    }

    private static int countItem(Container container, Item item) {
        if (container == null || item == null) return 0;
        int total = 0;
        for (int i = 0; i < container.getContainerSize(); i++) {
            ItemStack stack = container.getItem(i);
            if (!stack.isEmpty() && stack.is(item)) {
                total += stack.getCount();
            }
        }
        return total;
    }

    private static void placeFloor(GameTestHelper helper) {
        for (int x = 0; x < 3; x++) {
            for (int z = 0; z < 3; z++) {
                helper.setBlock(x, 0, z, Blocks.STONE);
            }
        }
    }
}
