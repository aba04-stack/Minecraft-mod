package com.abs.livingvillages;

import net.minecraft.nbt.CompoundTag;

/**
 * Single source of truth for active autonomous task flags stored in villager persistent data.
 *
 * <p>Every work controller previously maintained its own hand-copied subset of NBT flag checks,
 * which caused cross-subsystem interference whenever a new task type was added (for example,
 * couriers interrupting builders or social visits colliding with population food trips). All
 * task-exclusion queries delegate here so every subsystem sees the complete active task set.</p>
 */
public final class VillagerTaskCoordinator {
    public static final String TREE_WORK = "livingvillages_treework_active";
    public static final String TREE_REPLANT = "livingvillages_treework_replant_active";
    public static final String MINING = "livingvillages_mining_active";
    public static final String CAVE_RETURNING = VillagerCaveSupport.RETURNING;
    public static final String CAVE_SCOUT = "livingvillages_cave_scout_active";
    public static final String DEFENSE = "livingvillages_defense_has_route";
    public static final String LOGISTICS = "livingvillages_logistics_active";
    public static final String INDUSTRY_ROUTE = "livingvillages_industry_route_active";
    public static final String CRAFTING = VillageCraftingJobs.ACTIVE_KEY;
    public static final String BUILDER = VillageBuilder.ACTIVE_KEY;
    public static final String FARM_BUILDER = VillageFarmBuilder.ACTIVE_KEY;
    public static final String POPULATION = VillagePopulation.ACTIVE_KEY;
    public static final String LIVESTOCK = VillageLivestock.ACTIVE_KEY;
    public static final String AUTONOMY_DEPOSIT = "livingvillages_autonomy_target_active";
    public static final String AUTONOMY_HARVEST = VillagerAutonomy.HARVEST_ACTIVE_KEY;
    public static final String AUTONOMY_HARVEST_CYCLE = VillagerAutonomy.HARVEST_CYCLE_KEY;
    public static final String AUTONOMY_SEED_FETCH = VillagerAutonomy.SEED_FETCH_ACTIVE_KEY;

    private static final String[] ALL_WORK_KEYS = {
        TREE_WORK,
        TREE_REPLANT,
        MINING,
        CAVE_RETURNING,
        CAVE_SCOUT,
        DEFENSE,
        LOGISTICS,
        INDUSTRY_ROUTE,
        CRAFTING,
        BUILDER,
        FARM_BUILDER,
        POPULATION,
        LIVESTOCK,
        AUTONOMY_DEPOSIT,
        AUTONOMY_HARVEST,
        AUTONOMY_HARVEST_CYCLE,
        AUTONOMY_SEED_FETCH
    };

    private VillagerTaskCoordinator() {}

    /** True when the villager holds any active autonomous work or defense task. */
    public static boolean hasAnyWorkTask(CompoundTag data) {
        if (data == null) return false;
        for (String key : ALL_WORK_KEYS) {
            if (data.getBoolean(key)) return true;
        }
        return false;
    }

    /** True when the villager holds any active work task other than the listed excluded keys. */
    public static boolean hasOtherWorkTask(CompoundTag data, String... excludedKeys) {
        if (data == null) return false;
        for (String key : ALL_WORK_KEYS) {
            if (isExcluded(key, excludedKeys)) continue;
            if (data.getBoolean(key)) return true;
        }
        return false;
    }

    private static boolean isExcluded(String key, String[] excludedKeys) {
        if (excludedKeys == null) return false;
        for (String excluded : excludedKeys) {
            if (key.equals(excluded)) return true;
        }
        return false;
    }
}
