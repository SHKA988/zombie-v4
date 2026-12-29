package com.custom.zombieoverhaul;

import com.mojang.logging.LogUtils;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Zombie;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.eventbus.api.Event;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.fml.LogicalSide;
import net.minecraftforge.fml.ModList;
import org.slf4j.Logger;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Locale;

/**
 * Подключается к событиям стрельбы TaCZ (GunFireEvent) через рефлексию.
 * Реагирует на выстрелы любых стрелков: игроков, разбойников и выживших,
 * срывая толпу зомби в радиусе 48 блоков (или 22 блоков при наличии глушителя).
 */
public final class TaczGunSoundHook {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final String TAG_LAST_SHOT_ALERT = "zombieoverhaul_last_shot_alert";
    private static final double LOUD_SHOT_RADIUS = 48.0D;
    private static final double SILENCED_SHOT_RADIUS = 22.0D;
    private static final long ALERT_COOLDOWN_TICKS = 10L;

    private static Method mGetLogicalSide;
    private static Method mGetShooter;
    private static Method mGetGunItemStack;

    private static Method mGetIGunOrNull;
    private static Method mGetAttachmentId;
    private static Object muzzleAttachmentType;

    private TaczGunSoundHook() {}

    @SuppressWarnings("unchecked")
    public static void tryRegister() {
        if (!ModList.get().isLoaded("tacz")) {
            LOGGER.info("TaCZ not detected, skipping gunshot crowd aggro hook.");
            return;
        }
        try {
            Class<? extends Event> gunFireEventClass =
                    (Class<? extends Event>) Class.forName("com.tacz.guns.api.event.common.GunFireEvent");
            mGetLogicalSide = gunFireEventClass.getMethod("getLogicalSide");
            mGetShooter = gunFireEventClass.getMethod("getShooter");
            mGetGunItemStack = gunFireEventClass.getMethod("getGunItemStack");

            try {
                Class<?> iGunCls = Class.forName("com.tacz.guns.api.item.IGun");
                Class<?> attachTypeCls = Class.forName("com.tacz.guns.api.item.attachment.AttachmentType");
                mGetIGunOrNull = iGunCls.getMethod("getIGunOrNull", ItemStack.class);
                mGetAttachmentId = iGunCls.getMethod("getAttachmentId", ItemStack.class, attachTypeCls);
                muzzleAttachmentType = Enum.valueOf((Class<Enum>) attachTypeCls, "MUZZLE");
            } catch (Throwable ignored) {
                // Глушители не критичны — при ошибке используем стандартный радиус 48 блоков
            }

            MinecraftForge.EVENT_BUS.addListener(
                    EventPriority.NORMAL,
                    false,
                    gunFireEventClass,
                    TaczGunSoundHook::onGunFire
            );
            LOGGER.info("TaCZ gunshot crowd aggro hook registered (radius 48 / 22 silenced).");
        } catch (Throwable t) {
            LOGGER.error("Failed to hook TaCZ GunFireEvent", t);
        }
    }

    private static void onGunFire(Event event) {
        try {
            if (event.isCanceled()) return;
            Object side = mGetLogicalSide.invoke(event);
            if (side != LogicalSide.SERVER) return;

            LivingEntity shooter = (LivingEntity) mGetShooter.invoke(event);
            if (shooter == null || !shooter.isAlive()) return;
            if (shooter instanceof Zombie) return;
            if (shooter instanceof Player player && (player.isCreative() || player.isSpectator())) return;

            Level level = shooter.level();
            if (level.isClientSide()) return;

            long now = level.getGameTime();
            long lastAlert = shooter.getPersistentData().getLong(TAG_LAST_SHOT_ALERT);
            if (now - lastAlert < ALERT_COOLDOWN_TICKS) {
                return;
            }
            shooter.getPersistentData().putLong(TAG_LAST_SHOT_ALERT, now);

            ItemStack gunStack = (ItemStack) mGetGunItemStack.invoke(event);
            double radius = hasSilencer(gunStack) ? SILENCED_SHOT_RADIUS : LOUD_SHOT_RADIUS;
            double radiusSqr = radius * radius;

            AABB searchBox = shooter.getBoundingBox().inflate(radius);
            List<Zombie> zombies = level.getEntitiesOfClass(Zombie.class, searchBox);
            for (Zombie zombie : zombies) {
                if (!zombie.isAlive() || zombie.getType() == EntityType.ZOMBIFIED_PIGLIN) continue;
                double distSqr = zombie.distanceToSqr(shooter);
                if (distSqr > radiusSqr) continue;

                LivingEntity currentTarget = zombie.getTarget();
                if (currentTarget == null || !currentTarget.isAlive()) {
                    zombie.setTarget(shooter);
                    zombie.getNavigation().moveTo(shooter, 1.0D);
                } else if (currentTarget != shooter) {
                    double currentDistSqr = zombie.distanceToSqr(currentTarget);
                    // Если текущая цель далеко (> 6 блоков) и стрелок ближе, переключаем на стрелка
                    if (currentDistSqr > 36.0D && distSqr < currentDistSqr) {
                        zombie.setTarget(shooter);
                        zombie.getNavigation().moveTo(shooter, 1.0D);
                    }
                }
            }
        } catch (Throwable ignored) {}
    }

    private static boolean hasSilencer(ItemStack gunStack) {
        if (gunStack == null || gunStack.isEmpty() || mGetIGunOrNull == null || mGetAttachmentId == null || muzzleAttachmentType == null) {
            return false;
        }
        try {
            Object iGun = mGetIGunOrNull.invoke(null, gunStack);
            if (iGun == null) return false;
            ResourceLocation muzzleId = (ResourceLocation) mGetAttachmentId.invoke(iGun, gunStack, muzzleAttachmentType);
            if (muzzleId == null) return false;
            String path = muzzleId.getPath().toLowerCase(Locale.ROOT);
            return path.contains("silencer") || path.contains("suppressor") || path.contains("quiet");
        } catch (Throwable t) {
            return false;
        }
    }
}
