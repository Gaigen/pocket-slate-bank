package com.gaigen.slatebank;

import net.minecraft.Util;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;

import java.util.function.Predicate;

import static com.gaigen.slatebank.BankLedger.Kind;

public final class BankGameplay {
    private BankGameplay() {}

    public static boolean mobType(EntityType<?> entity) {
        return entity != EntityType.PLAYER && (entity.getCategory() != MobCategory.MISC
                || entity == EntityType.IRON_GOLEM || entity == EntityType.SNOW_GOLEM
                || entity == EntityType.VILLAGER || entity == EntityType.WANDERING_TRADER);
    }

    static String blockTarget(String value) {
        return target(BuiltInRegistries.BLOCK, value, block -> block != Blocks.AIR && block != Blocks.CAVE_AIR && block != Blocks.VOID_AIR,
                "Choose a registered block or a block tag.");
    }

    static String mobTarget(String value) {
        return target(BuiltInRegistries.ENTITY_TYPE, value, BankGameplay::mobType, "Choose a registered mob or an entity tag.");
    }

    private static <T> String target(Registry<T> registry, String value, Predicate<T> allowed, String message) {
        boolean tag = value.startsWith("#");
        var id = ResourceLocation.tryParse(tag ? value.substring(1) : value);
        BankLedger.require(id != null, message);
        if (tag) BankLedger.require(registry.getTag(TagKey.create(registry.key(), id)).isPresent(), message);
        else BankLedger.require(registry.containsKey(id) && allowed.test(registry.get(id)), message);
        return (tag ? "#" : "") + id;
    }

    private static <T> boolean matches(Registry<T> registry, T entry, String target) {
        if (!target.startsWith("#")) return registry.getKey(entry).toString().equals(target);
        var key = ResourceLocation.parse(target.substring(1));
        return registry.wrapAsHolder(entry).is(TagKey.create(registry.key(), key));
    }

    static String blockLabel(String target) {
        return target.startsWith("#") ? tagLabel(target) : BuiltInRegistries.BLOCK.getOptional(ResourceLocation.parse(target))
                .map(Block::getName).map(component -> component.getString()).orElse(target);
    }

    static String mobLabel(String target) {
        return target.startsWith("#") ? tagLabel(target) : BuiltInRegistries.ENTITY_TYPE.getOptional(ResourceLocation.parse(target))
                .map(EntityType::getDescription).map(component -> component.getString()).orElse(target);
    }

    private static String tagLabel(String target) {
        String path = ResourceLocation.parse(target.substring(1)).getPath().replace('_', ' ').replace('/', ' ');
        return Character.toUpperCase(path.charAt(0)) + path.substring(1);
    }

    public static void mined(ServerPlayer player, Block block, BlockPos position) {
        var ledger = BankLedger.get(player.server);
        var dimension = player.level().dimension().location().toString();
        boolean placed = BuiltInRegistries.BLOCK.getKey(block).toString().equals(ledger.forgetPlacement(dimension, position.asLong()));
        if (player.isCreative() || player.isSpectator()) return;
        if (ledger.account(player.getUUID()) == null) return;
        long now = System.currentTimeMillis();
        for (var rule : ledger.rules()) {
            if (!rule.active() || !rule.inDimension(dimension)) continue;
            var goal = rule.goal(Kind.MINING);
            if (goal != null && matches(BuiltInRegistries.BLOCK, block, goal.source())) {
                ledger.mine(player.getUUID(), rule, goal, dimension + "/" + position.asLong(), placed, now);
            }
        }
    }

    public static void placed(ServerLevel level, Block block, BlockPos position) {
        var ledger = BankLedger.get(level.getServer());
        var dimension = level.dimension().location().toString();
        for (var rule : ledger.rules()) {
            if (rule.automatic() && rule.inDimension(dimension) && matches(BuiltInRegistries.BLOCK, block, rule.source())) {
                ledger.markPlaced(dimension, position.asLong(), BuiltInRegistries.BLOCK.getKey(block).toString());
                return;
            }
        }
        ledger.forgetPlacement(dimension, position.asLong());
    }

    public static void broken(ServerLevel level, BlockPos position) {
        BankLedger.get(level.getServer()).forgetPlacement(level.dimension().location().toString(), position.asLong());
    }

    public static void moved(ServerLevel level, Block block, BlockPos from, BlockPos to) {
        var ledger = BankLedger.get(level.getServer());
        var dimension = level.dimension().location().toString();
        String old = ledger.forgetPlacement(dimension, from.asLong());
        if (BuiltInRegistries.BLOCK.getKey(block).toString().equals(old)) ledger.markPlaced(dimension, to.asLong(), old);
        else ledger.forgetPlacement(dimension, to.asLong());
    }

    public static void hunted(ServerPlayer player, Entity victim) {
        if (player.isCreative() || player.isSpectator() || !(victim instanceof Mob mob)) return;
        var ledger = BankLedger.get(player.server);
        if (ledger.account(player.getUUID()) == null) return;
        var dimension = mob.level().dimension().location().toString();
        long now = System.currentTimeMillis();
        for (var rule : ledger.rules()) {
            if (!rule.active() || !rule.inDimension(dimension)) continue;
            var goal = rule.goal(Kind.HUNTING);
            if (goal != null && matches(BuiltInRegistries.ENTITY_TYPE, mob.getType(), goal.source())) {
                ledger.advance(player.getUUID(), rule, goal, 1, now);
            }
        }
    }

    public static void fished(ServerPlayer player, int amount) {
        advance(player, Kind.FISHING, amount);
    }

    public static void playTick(ServerPlayer player) {
        if (player.tickCount % 20 != 0 || !player.isAlive() || Util.getMillis() - player.getLastActionTime() > 45_000) return;
        advance(player, Kind.PLAYTIME, 1);
    }

    private static void advance(ServerPlayer player, Kind type, int amount) {
        if (amount <= 0 || player.isCreative() || player.isSpectator()) return;
        var ledger = BankLedger.get(player.server);
        if (ledger.account(player.getUUID()) == null) return;
        var dimension = player.level().dimension().location().toString();
        long now = System.currentTimeMillis();
        for (var rule : ledger.rules()) {
            if (!rule.active() || !rule.inDimension(dimension)) continue;
            var goal = rule.goal(type);
            if (goal != null) ledger.advance(player.getUUID(), rule, goal, amount, now);
        }
    }
}
