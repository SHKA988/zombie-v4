package com.custom.zombieoverhaul;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.RandomSource;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.goal.WrappedGoal;
import net.minecraft.world.entity.ai.goal.target.NearestAttackableTargetGoal;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Zombie;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.EntityJoinLevelEvent;
import net.minecraftforge.event.entity.living.LivingDropsEvent;
import net.minecraftforge.event.entity.living.MobSpawnEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.List;
import java.util.Set;
import java.util.UUID;

@Mod(ZombieOverhaulMod.MOD_ID)
public class ZombieOverhaulMod {
    public static final String MOD_ID = "zombieoverhaul";

    private static final String TAG_ROLE = "zombieoverhaul_role";
    private static final String TAG_HP_INIT = "zombieoverhaul_hp_init";
    private static final String TAG_GEAR_INIT = "zombieoverhaul_gear_init";

    private static final String ROLE_NORMAL = "normal";
    private static final String ROLE_RUNNER = "runner";
    private static final String ROLE_JUGGERNAUT = "juggernaut";

    private static final float JUGGERNAUT_CHANCE = 0.10F; // 10%
    private static final float RUNNER_CHANCE = 0.20F;     // 20% (остальные 70% — обычные)

    private static final double NORMAL_MAX_HEALTH = 36.0D;     // 18 сердец
    private static final double RUNNER_MAX_HEALTH = 36.0D;     // 18 сердец
    private static final double JUGGERNAUT_MAX_HEALTH = 64.0D; // 32 сердца
    private static final double RUNNER_SPEED = 0.38D;
    private static final double TARGET_FOLLOW_RANGE = 48.0D;

    private static final UUID ZOMBIE_DAMAGE_UUID = UUID.fromString("a7b8c9d0-1234-4567-89ab-cdef01234567");
    private static final UUID ZOMBIE_HEALTH_UUID = UUID.fromString("b8c9d0e1-2345-5678-9abc-def012345678");
    private static final UUID ZOMBIE_FOLLOW_UUID = UUID.fromString("c9d0e1f2-3456-4789-abcd-ef0123456701");
    private static final UUID ZOMBIE_SPEED_UUID = UUID.fromString("d0e1f2a3-4567-489a-bcde-f01234567802");
    private static final UUID ZOMBIE_KB_RES_UUID = UUID.fromString("e1f2a3b4-5678-49ab-cdef-012345678903");
    private static final UUID ZOMBIE_ARMOR_UUID = UUID.fromString("f2a3b4c5-6789-4abc-def0-123456789004");

    private static final Set<EntityType<?>> REPLACED_MOBS = Set.of(
            EntityType.SKELETON,
            EntityType.SPIDER,
            EntityType.WITCH,
            EntityType.CREEPER
    );

    public ZombieOverhaulMod() {
        MinecraftForge.EVENT_BUS.register(this);
        TaczGunSoundHook.tryRegister();
    }

    @SubscribeEvent
    public void onFinalizeSpawn(MobSpawnEvent.FinalizeSpawn event) {
        Entity entity = event.getEntity();
        if (entity.getType() == EntityType.PHANTOM) {
            event.setSpawnCancelled(true);
            return;
        }
        if (REPLACED_MOBS.contains(entity.getType()) && event.getSpawnType() == MobSpawnType.NATURAL) {
            if (event.getLevel() instanceof ServerLevel serverLevel) {
                event.setSpawnCancelled(true);
                spawnZombieAt(
                        serverLevel,
                        entity.getX(),
                        entity.getY(),
                        entity.getZ(),
                        entity.getYRot(),
                        entity.getXRot()
                );
            }
        }
    }

    @SubscribeEvent
    public void onEntityJoin(EntityJoinLevelEvent event) {
        if (event.getLevel().isClientSide()) return;
        if (!(event.getEntity() instanceof Zombie zombie)) return;
        if (zombie.getType() == EntityType.ZOMBIFIED_PIGLIN) return;

        CompoundTag data = zombie.getPersistentData();
        String role = data.getString(TAG_ROLE);
        if (role.isEmpty()) {
            float roll = zombie.getRandom().nextFloat();
            if (roll < JUGGERNAUT_CHANCE) {
                role = ROLE_JUGGERNAUT;
            } else if (roll < JUGGERNAUT_CHANCE + RUNNER_CHANCE) {
                role = ROLE_RUNNER;
            } else {
                role = ROLE_NORMAL;
            }
            data.putString(TAG_ROLE, role);
        }

        // 1. x1.4 урона (сохранено из v1.0.0)
        AttributeInstance damageAttr = zombie.getAttribute(Attributes.ATTACK_DAMAGE);
        if (damageAttr != null && damageAttr.getModifier(ZOMBIE_DAMAGE_UUID) == null) {
            damageAttr.addPermanentModifier(new AttributeModifier(
                    ZOMBIE_DAMAGE_UUID,
                    "Zombie x1.4 Damage Boost",
                    0.4D,
                    AttributeModifier.Operation.MULTIPLY_TOTAL
            ));
        }

        // 2. Дальность обнаружения FOLLOW_RANGE = 48
        AttributeInstance followAttr = zombie.getAttribute(Attributes.FOLLOW_RANGE);
        if (followAttr != null && followAttr.getModifier(ZOMBIE_FOLLOW_UUID) == null) {
            double delta = TARGET_FOLLOW_RANGE - followAttr.getBaseValue();
            if (Math.abs(delta) > 0.01D) {
                followAttr.addPermanentModifier(new AttributeModifier(
                        ZOMBIE_FOLLOW_UUID,
                        "Zombie 48 Follow Range",
                        delta,
                        AttributeModifier.Operation.ADDITION
                ));
            }
        }

        // 3. Здоровье и уникальные параметры по ролям
        double targetHealth;
        if (ROLE_JUGGERNAUT.equals(role)) {
            targetHealth = JUGGERNAUT_MAX_HEALTH; // 32 сердца (64 HP)

            AttributeInstance kbAttr = zombie.getAttribute(Attributes.KNOCKBACK_RESISTANCE);
            if (kbAttr != null && kbAttr.getModifier(ZOMBIE_KB_RES_UUID) == null) {
                double delta = Math.max(0.0D, 1.0D - kbAttr.getBaseValue());
                kbAttr.addPermanentModifier(new AttributeModifier(
                        ZOMBIE_KB_RES_UUID,
                        "Juggernaut Knockback Resistance",
                        delta,
                        AttributeModifier.Operation.ADDITION
                ));
            }

            AttributeInstance armorAttr = zombie.getAttribute(Attributes.ARMOR);
            if (armorAttr != null && armorAttr.getModifier(ZOMBIE_ARMOR_UUID) == null) {
                armorAttr.addPermanentModifier(new AttributeModifier(
                        ZOMBIE_ARMOR_UUID,
                        "Juggernaut Natural Armor",
                        8.0D,
                        AttributeModifier.Operation.ADDITION
                ));
            }

            // Визуальная броня громилы (без дропа при смерти)
            if (!data.getBoolean(TAG_GEAR_INIT)) {
                data.putBoolean(TAG_GEAR_INIT, true);
                if (zombie.getItemBySlot(EquipmentSlot.HEAD).isEmpty()) {
                    zombie.setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.IRON_HELMET));
                    zombie.setDropChance(EquipmentSlot.HEAD, 0.0F);
                }
                if (zombie.getItemBySlot(EquipmentSlot.CHEST).isEmpty()) {
                    zombie.setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.IRON_CHESTPLATE));
                    zombie.setDropChance(EquipmentSlot.CHEST, 0.0F);
                }
            }
        } else if (ROLE_RUNNER.equals(role)) {
            targetHealth = RUNNER_MAX_HEALTH; // 18 сердец (36 HP)

            AttributeInstance speedAttr = zombie.getAttribute(Attributes.MOVEMENT_SPEED);
            if (speedAttr != null && speedAttr.getModifier(ZOMBIE_SPEED_UUID) == null) {
                double delta = RUNNER_SPEED - speedAttr.getBaseValue();
                if (Math.abs(delta) > 0.001D) {
                    speedAttr.addPermanentModifier(new AttributeModifier(
                            ZOMBIE_SPEED_UUID,
                            "Runner Speed 0.38",
                            delta,
                            AttributeModifier.Operation.ADDITION
                    ));
                }
            }
        } else {
            targetHealth = NORMAL_MAX_HEALTH; // 18 сердец (36 HP)
        }

        AttributeInstance healthAttr = zombie.getAttribute(Attributes.MAX_HEALTH);
        if (healthAttr != null && healthAttr.getModifier(ZOMBIE_HEALTH_UUID) == null) {
            double delta = targetHealth - healthAttr.getBaseValue();
            if (Math.abs(delta) > 0.01D) {
                healthAttr.addPermanentModifier(new AttributeModifier(
                        ZOMBIE_HEALTH_UUID,
                        "Zombie Role Health",
                        delta,
                        AttributeModifier.Operation.ADDITION
                ));
            }
        }

        if (!data.getBoolean(TAG_HP_INIT)) {
            data.putBoolean(TAG_HP_INIT, true);
            zombie.setHealth(zombie.getMaxHealth());
        }

        // 4. Агрессия ко всем животным
        addAnimalTargetGoal(zombie);
    }

    private void addAnimalTargetGoal(Zombie zombie) {
        for (WrappedGoal wrapped : zombie.targetSelector.getAvailableGoals()) {
            if (wrapped.getGoal() instanceof ZombieAttackAnimalGoal) {
                return;
            }
        }
        zombie.targetSelector.addGoal(4, new ZombieAttackAnimalGoal(zombie));
    }

    @SubscribeEvent
    public void onZombieDrops(LivingDropsEvent event) {
        if (!(event.getEntity() instanceof Zombie zombie)) return;
        if (zombie.getType() == EntityType.ZOMBIFIED_PIGLIN) return;

        RandomSource random = zombie.getRandom();
        double x = zombie.getX();
        double y = zombie.getY();
        double z = zombie.getZ();

        // Уголь: 20% шанс, 1-3 шт.
        if (random.nextFloat() < 0.20F) {
            int count = 1 + random.nextInt(3);
            event.getDrops().add(new ItemEntity(zombie.level(), x, y, z, new ItemStack(Items.COAL, count)));
        }
        // Нить: 17% шанс, 1-3 шт.
        if (random.nextFloat() < 0.17F) {
            int count = 1 + random.nextInt(3);
            event.getDrops().add(new ItemEntity(zombie.level(), x, y, z, new ItemStack(Items.STRING, count)));
        }
        // Порох: 10% шанс, 1-2 шт.
        if (random.nextFloat() < 0.10F) {
            int count = 1 + random.nextInt(2);
            event.getDrops().add(new ItemEntity(zombie.level(), x, y, z, new ItemStack(Items.GUNPOWDER, count)));
        }
    }

    @SubscribeEvent
    public void onLevelTick(TickEvent.LevelTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        if (!(event.level instanceof ServerLevel level)) return;
        if (!level.dimension().equals(Level.OVERWORLD)) return;
        if (level.getDifficulty() == Difficulty.PEACEFUL) return;
        if (!level.isDay()) return;
        if (level.getGameTime() % 200L != 0L) return;

        List<ServerPlayer> players = level.players();
        if (players.isEmpty()) return;

        RandomSource random = level.getRandom();
        ServerPlayer player = players.get(random.nextInt(players.size()));

        int nearbyZombies = level.getEntitiesOfClass(Zombie.class, player.getBoundingBox().inflate(64.0D)).size();
        if (nearbyZombies >= 24) return;

        double angle = random.nextDouble() * Math.PI * 2.0D;
        double dist = 24.0D + random.nextDouble() * 32.0D;
        int baseX = (int) Math.floor(player.getX() + Math.cos(angle) * dist);
        int baseZ = (int) Math.floor(player.getZ() + Math.sin(angle) * dist);

        BlockPos baseQuery = new BlockPos(baseX, 0, baseZ);
        if (!level.hasChunkAt(baseQuery)) return;

        BlockPos basePos = level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, baseQuery);
        BlockState baseGround = level.getBlockState(basePos.below());
        if (!baseGround.blocksMotion() || !baseGround.getFluidState().isEmpty() || !level.getFluidState(basePos).isEmpty()) {
            return;
        }

        // 40% шанс дневной группы до 6-7 зомби (от 3 до 7 шт.), иначе одиночный зомби
        int groupSize = random.nextFloat() < 0.40F ? (3 + random.nextInt(5)) : 1;

        for (int i = 0; i < groupSize; i++) {
            int offsetX = i == 0 ? 0 : (random.nextInt(7) - 3);
            int offsetZ = i == 0 ? 0 : (random.nextInt(7) - 3);
            BlockPos memberQuery = new BlockPos(baseX + offsetX, 0, baseZ + offsetZ);
            if (!level.hasChunkAt(memberQuery)) continue;

            BlockPos spawnPos = level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, memberQuery);
            BlockState ground = level.getBlockState(spawnPos.below());
            if (!ground.blocksMotion() || !ground.getFluidState().isEmpty() || !level.getFluidState(spawnPos).isEmpty()) {
                continue;
            }

            spawnZombieAt(
                    level,
                    spawnPos.getX() + 0.5D,
                    spawnPos.getY(),
                    spawnPos.getZ() + 0.5D,
                    random.nextFloat() * 360.0F,
                    0.0F
            );
        }
    }

    private void spawnZombieAt(ServerLevel level, double x, double y, double z, float yRot, float xRot) {
        Zombie zombie = EntityType.ZOMBIE.create(level);
        if (zombie == null) return;
        zombie.moveTo(x, y, z, yRot, xRot);
        zombie.finalizeSpawn(level, level.getCurrentDifficultyAt(zombie.blockPosition()), MobSpawnType.NATURAL, null, null);
        level.addFreshEntity(zombie);
    }

    private static class ZombieAttackAnimalGoal extends NearestAttackableTargetGoal<Animal> {
        public ZombieAttackAnimalGoal(Zombie zombie) {
            super(zombie, Animal.class, true);
        }
    }
}
