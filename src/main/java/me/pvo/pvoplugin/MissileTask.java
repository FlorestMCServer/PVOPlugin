package me.pvo.pvoplugin;

import ru.florestdev.florestRollback.FlorestRollback;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.block.Block;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.Vector;

import java.util.UUID;

/**
 * Ракета для Folia.
 *
 * Все обращения к чанкам/блокам выполняются строго в регионе цели.
 * Загрузка чанков — только через getChunkAtAsync. Форс-тикеты
 * ставятся/снимаются внутри региональных задач.
 */
public class MissileTask {

    private static final double STEP_FAST   = 4.2;
    private static final double STEP_NORMAL = 2.5;

    private static final int NUKE_DEFAULT_RADIUS = 300;
    private static final int NUKE_STEP_PER_TICK  = 6;
    private static final int NUKE_TICK_PERIOD    = 2;
    private static final int NUKE_RING_THICKNESS = 6;

    private final String type;
    private final Entity targetEntity;
    private Location lastTargetLoc;
    private final double speed;

    private volatile Location currentLoc;
    private volatile Vector currentDir = new Vector(0, -1, 0);

    private volatile ArmorStand missile;
    private final UUID targetEntityId;
    private volatile UUID missileId;

    private boolean alerted = false;
    private int currentNukeRadius = 0;
    private volatile boolean finished = false;

    private volatile Chunk lastForcedChunk;

    public MissileTask(Location start, Location target, String type, Entity targetEntity) {
        this.type = type.toLowerCase();
        this.targetEntity = targetEntity;
        this.targetEntityId = (targetEntity != null) ? targetEntity.getUniqueId() : null;
        this.lastTargetLoc = target.clone();
        this.currentLoc = start.clone();
        this.speed = (this.type.equals("pvo_internal") || this.type.equals("fast")) ? STEP_FAST : STEP_NORMAL;

        // Спавн сущности в регионе старта (асинхронная подгрузка чанка старта)
        spawnMissileAt(start);
        startFlightTask();
    }

    // =========================================================================
    //  СПАВН РАКЕТЫ
    // =========================================================================

    private void spawnMissileAt(Location loc) {
        final Location spawnLoc = loc.clone();
        final int cx = spawnLoc.getBlockX() >> 4;
        final int cz = spawnLoc.getBlockZ() >> 4;

        // Асинхронно грузим чанк старта, затем спавним в его регионе
        spawnLoc.getWorld().getChunkAtAsync(cx, cz, true).thenAccept(chunk -> {
            Bukkit.getRegionScheduler().execute(PVOPlugin.getInstance(), spawnLoc, () -> {
                try {
                    chunk.addPluginChunkTicket(PVOPlugin.getInstance());
                    ArmorStand as = (ArmorStand) spawnLoc.getWorld().spawnEntity(spawnLoc, EntityType.ARMOR_STAND);
                    as.setVisible(false);
                    as.setMarker(true);
                    as.setGravity(false);
                    as.setSmall(true);
                    as.setInvulnerable(true);
                    as.getEquipment().setHelmet(new ItemStack(Material.DRAGON_EGG));
                    this.missile = as;
                    this.missileId = as.getUniqueId();
                } catch (Throwable t) {
                    PVOPlugin.getInstance().getLogger().warning("[PVO] spawnMissile: " + t.getMessage());
                }
            });
        }).exceptionally(ex -> {
            PVOPlugin.getInstance().getLogger().warning("[PVO] Не удалось загрузить чанк старта: " + ex.getMessage());
            return null;
        });
    }

    // =========================================================================
    //  БЕЗОПАСНОЕ УДАЛЕНИЕ СУЩНОСТИ
    // =========================================================================

    private void safeRemoveEntity(UUID id) {
        if (id == null) return;
        Entity e = Bukkit.getEntity(id);
        if (e == null) return;
        try {
            e.getScheduler().run(PVOPlugin.getInstance(), (task) -> {
                try { if (e.isValid()) e.remove(); } catch (Throwable ignored) {}
            }, null);
        } catch (Throwable ignored) {}
    }

    // =========================================================================
    //  ОСНОВНОЙ ЦИКЛ ПОЛЁТА (глобальный тик — только вычисления)
    // =========================================================================

    private void startFlightTask() {
        Bukkit.getGlobalRegionScheduler().runAtFixedRate(PVOPlugin.getInstance(), (task) -> {
            if (finished) {
                task.cancel();
                return;
            }

            if (targetEntityId != null) {
                Entity te = Bukkit.getEntity(targetEntityId);
                if (te != null && te.isValid()) {
                    try {
                        // Читаем локацию цели из её региона
                        final Location[] holder = new Location[1];
                        te.getScheduler().run(PVOPlugin.getInstance(), (t) -> holder[0] = te.getLocation(), null);
                        if (holder[0] != null) this.lastTargetLoc = holder[0];
                    } catch (Throwable ignored) {}
                }
            }

            Location loc = this.currentLoc.clone();

            if (loc.getWorld() == null || lastTargetLoc.getWorld() == null
                    || !loc.getWorld().equals(lastTargetLoc.getWorld())) {
                abort();
                task.cancel();
                return;
            }

            double dist = loc.distance(lastTargetLoc);

            if (!alerted && dist < 200.0 && !type.equals("pvo_internal")) {
                alertPlayersInChat(lastTargetLoc, 200);
                alerted = true;
            }

            // Достигли цели — взрываем в регионе цели
            if (dist < speed) {
                finished = true;
                final Location impact = lastTargetLoc.clone();

                Bukkit.getRegionScheduler().runDelayed(PVOPlugin.getInstance(), impact, (t) -> {
                    try {
                        explode(impact);
                    } finally {
                        Bukkit.getRegionScheduler().runDelayed(PVOPlugin.getInstance(), impact, (t2) -> {
                            releaseForcedChunk(impact);
                        }, 100L);
                    }
                }, 2L);

                task.cancel();
                return;
            }

            Vector dir = lastTargetLoc.toVector().subtract(loc.toVector()).normalize();
            Location next = loc.clone().add(dir.clone().multiply(speed));
            next.setDirection(dir);

            this.currentLoc = next;
            this.currentDir = dir;

            moveExistingMissile(next);
        }, 1L, 1L);
    }

    private void moveExistingMissile(Location at) {
        final Location to = at.clone();
        final ArmorStand as = this.missile;
        if (as == null || !as.isValid()) return;

        final int cx = to.getBlockX() >> 4;
        final int cz = to.getBlockZ() >> 4;

        // Асинхронно подгружаем чанк, чтобы телепорт не падал на незагруженном чанке
        to.getWorld().getChunkAtAsync(cx, cz, true).thenAccept(chunk -> {
            try {
                // Тикет ставим в регионе этого чанка
                Bukkit.getRegionScheduler().execute(PVOPlugin.getInstance(), to, () -> {
                    try { chunk.addPluginChunkTicket(PVOPlugin.getInstance()); } catch (Throwable ignored) {}
                    this.lastForcedChunk = chunk;
                });

                as.teleportAsync(to).thenAccept(success -> {
                    if (!Boolean.TRUE.equals(success)) return;
                    try {
                        Bukkit.getRegionScheduler().execute(PVOPlugin.getInstance(), to, () -> {
                            to.getWorld().spawnParticle(Particle.FLAME, to, 3, 0.05, 0.05, 0.05, 0.02);
                            to.getWorld().spawnParticle(Particle.SMOKE, to, 2, 0.05, 0.05, 0.05, 0.02);
                        });
                    } catch (Throwable ignored) {}
                });
            } catch (Throwable t) {
                this.missile = null;
            }
        }).exceptionally(ex -> {
            this.missile = null;
            return null;
        });
    }

    private void abort() {
        finished = true;
        safeRemoveEntity(this.missileId);
        releaseForcedChunk(currentLoc);
    }

    private void releaseForcedChunk(Location at) {
        final Chunk c = this.lastForcedChunk;
        this.lastForcedChunk = null;
        if (c == null || at == null) return;
        try {
            Bukkit.getRegionScheduler().execute(PVOPlugin.getInstance(), at, () -> {
                try { c.removePluginChunkTicket(PVOPlugin.getInstance()); } catch (Throwable ignored) {}
            });
        } catch (Throwable ignored) {}
    }

    // =========================================================================
    //  ВЗРЫВ (в регионе цели)
    // =========================================================================

    private void explode(Location center) {
        safeRemoveEntity(this.missileId);

        FlorestRollback api = getFlorestRollback();

        if (type.equals("nuke")) {
            runNuke(center, api);
        } else if (type.equals("pvo_internal")) {
            center.getWorld().spawnParticle(Particle.EXPLOSION_EMITTER, center, 1);
            center.getWorld().playSound(center, Sound.ENTITY_GENERIC_EXPLODE, 1.0F, 2.0F);
            if (targetEntityId != null) {
                Entity te = Bukkit.getEntity(targetEntityId);
                if (te != null) {
                    try {
                        te.getScheduler().run(PVOPlugin.getInstance(), (task) -> {
                            try { if (te.isValid()) te.remove(); } catch (Throwable ignored) {}
                        }, null);
                    } catch (Throwable ignored) {}
                }
            }
        } else {
            float power = type.equals("heavy") ? 12.0F : 8.0F;
            String loggerName = type.equals("heavy") ? "#HeavyMissile" : "#Missile";

            center.getWorld().createExplosion(center, power, false, false);

            int radius = (int) power;
            for (int x = -radius; x <= radius; x++) {
                for (int y = -radius; y <= radius; y++) {
                    for (int z = -radius; z <= radius; z++) {
                        Location l = center.clone().add(x, y, z);
                        if (l.distanceSquared(center) <= (double) radius * radius) {
                            Block b = l.getBlock();
                            if (b.getType() != Material.AIR && b.getType() != Material.BEDROCK) {
                                if (api != null) {
                                    api.addLog(
                                            loggerName,
                                            l.getWorld().getName(),
                                            l.getBlockX(), l.getBlockY(), l.getBlockZ(),
                                            b.getBlockData().getAsString(),
                                            "minecraft:air"
                                    );
                                }
                                b.setType(Material.AIR, false);
                            }
                        }
                    }
                }
            }
        }
    }

    // =========================================================================
    //  ЯДЕРКА
    // =========================================================================

    private void runNuke(final Location center, final FlorestRollback api) {
        final int rMax = Math.max(
                1,
                PVOPlugin.getInstance().getConfig().getInt("settings.nuke-radius", NUKE_DEFAULT_RADIUS)
        );

        final double blindRadius = rMax * 2.0;
        for (Player p : center.getWorld().getPlayers()) {
            if (p.getWorld().equals(center.getWorld())
                    && p.getLocation().distanceSquared(center) < blindRadius * blindRadius) {
                p.addPotionEffect(new PotionEffect(PotionEffectType.BLINDNESS, 300, 1));
                p.sendMessage("§4§l[NUCLEAR] §fОслепляющая вспышка! Зафиксирована детонация.");
            }
        }

        center.getWorld().playSound(center, Sound.ENTITY_GENERIC_EXPLODE, 4.0F, 0.5F);
        center.getWorld().playSound(center, Sound.ENTITY_LIGHTNING_BOLT_THUNDER, 6.0F, 0.4F);

        Bukkit.getRegionScheduler().runAtFixedRate(PVOPlugin.getInstance(), center, (task) -> {
            if (currentNukeRadius > rMax) {
                task.cancel();
                spawnRadiationZone(center, rMax);
                return;
            }

            final int r = currentNukeRadius;
            final int inner = Math.max(0, r - NUKE_RING_THICKNESS);

            final double rSq = (double) r * (double) r;
            for (Player p : center.getWorld().getPlayers()) {
                if (p.getWorld().equals(center.getWorld())
                        && p.getLocation().distanceSquared(center) <= rSq) {
                    applyRadiationEffects(p);
                }
            }

            final int worldX = center.getBlockX();
            final int worldY = center.getBlockY();
            final int worldZ = center.getBlockZ();

            for (int y = -r; y <= r; y++) {
                final int dy2 = y * y;
                if (dy2 > r * r) continue;

                final int outerXZ = (int) Math.floor(Math.sqrt((double) (r * r - dy2)));
                final int innerXZ = (dy2 >= inner * inner)
                        ? 0
                        : (int) Math.floor(Math.sqrt((double) (inner * inner - dy2)));

                for (int x = -outerXZ; x <= outerXZ; x++) {
                    final int dx2 = x * x;
                    if (dx2 + dy2 > r * r) continue;
                    if (dy2 + dx2 <= inner * inner) continue;

                    final int outerZ = (int) Math.floor(Math.sqrt((double) (r * r - dy2 - dx2)));

                    for (int z = -outerZ; z <= outerZ; z++) {
                        final int dz2 = z * z;
                        final int d2 = dx2 + dy2 + dz2;
                        if (d2 > r * r) continue;
                        if (d2 <= inner * inner) continue;

                        Block b = center.getWorld().getBlockAt(worldX + x, worldY + y, worldZ + z);
                        Material mt = b.getType();
                        if (mt == Material.AIR || mt == Material.BEDROCK) continue;

                        if (api != null) {
                            api.addLog(
                                    "#NuclearMissile",
                                    b.getWorld().getName(),
                                    b.getX(), b.getY(), b.getZ(),
                                    b.getBlockData().getAsString(),
                                    "minecraft:air"
                            );
                        }
                        b.setType(Material.AIR, false);
                    }
                }
            }

            center.getWorld().spawnParticle(Particle.GLOW, center, 120, r, Math.min(r, 12), r, 0.1);
            center.getWorld().spawnParticle(Particle.EXPLOSION_EMITTER, center, 1);
            center.getWorld().spawnParticle(Particle.FLAME, center, 200,
                    r * 0.8, Math.min(r, 16), r * 0.8, 0.05);

            if (Math.random() > 0.7) {
                center.getWorld().playSound(center, Sound.ENTITY_GENERIC_EXPLODE, 3.0F, 0.6F);
            }

            currentNukeRadius += NUKE_STEP_PER_TICK;
        }, 0L, NUKE_TICK_PERIOD);
    }

    // =========================================================================
    //  РАДИАЦИЯ
    // =========================================================================

    private void applyRadiationEffects(Player player) {
        boolean hasFullProtection = true;
        ItemStack[] armor = player.getInventory().getArmorContents();
        for (ItemStack piece : armor) {
            if (piece == null || !piece.getType().name().startsWith("NETHERITE_")) {
                hasFullProtection = false;
                break;
            }
        }

        if (hasFullProtection) {
            player.removePotionEffect(PotionEffectType.WITHER);
            player.removePotionEffect(PotionEffectType.HUNGER);
            player.spigot().sendMessage(net.md_5.bungee.api.ChatMessageType.ACTION_BAR,
                    new net.md_5.bungee.api.chat.TextComponent("§9🛡 Защита брони: Радиация заблокирована"));
            if (Math.random() > 0.9) {
                player.playSound(player.getLocation(), Sound.BLOCK_IRON_DOOR_CLOSE, 0.2f, 2.0f);
            }
        } else {
            player.spigot().sendMessage(net.md_5.bungee.api.ChatMessageType.ACTION_BAR,
                    new net.md_5.bungee.api.chat.TextComponent("§4☢ §lВЫСОКИЙ УРОВЕНЬ РАДИАЦИИ §2☢"));
            player.addPotionEffect(new PotionEffect(PotionEffectType.WITHER, 200, 1));
            player.addPotionEffect(new PotionEffect(PotionEffectType.HUNGER, 300, 2));
            if (Math.random() > 0.7) {
                player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_BIT, 0.8f, 2.0f);
            }
        }
    }

    private void spawnRadiationZone(Location center, int radius) {
        final Location c = center.clone();

        Bukkit.getRegionScheduler().execute(PVOPlugin.getInstance(), c, () -> {
            c.getWorld().spawn(c, org.bukkit.entity.AreaEffectCloud.class, cloud -> {
                cloud.setRadius(radius);
                cloud.setDuration(20 * 60 * 20);
                cloud.setWaitTime(0);
                cloud.setParticle(Particle.SMOKE);

                cloud.getScheduler().runAtFixedRate(PVOPlugin.getInstance(), (task) -> {
                    if (!cloud.isValid()) {
                        task.cancel();
                        return;
                    }
                    final double cr2 = cloud.getRadius() * cloud.getRadius();
                    for (Player p : cloud.getWorld().getPlayers()) {
                        if (p.getLocation().distanceSquared(cloud.getLocation()) <= cr2) {
                            applyRadiationEffects(p);
                        }
                    }
                    if (Math.random() > 0.8) {
                        cloud.getWorld().spawnParticle(Particle.ASH, cloud.getLocation(), 200,
                                radius / 2.0, 4, radius / 2.0, 0.01);
                    }
                }, null, 20L, 20L);
            });
        });
    }

    // =========================================================================
    //  ВСПОМОГАТЕЛЬНОЕ
    // =========================================================================

    private void alertPlayersInChat(Location target, int radius) {
        String msg = "§c§l[РАДАР] §fЗафиксирована воздушная угроза! Координаты: §e"
                + target.getBlockX() + " " + target.getBlockY() + " " + target.getBlockZ();
        for (Player p : target.getWorld().getPlayers()) {
            if (p.getWorld().equals(target.getWorld())
                    && p.getLocation().distance(target) <= (double) radius) {
                p.sendMessage("");
                p.sendMessage(msg);
                p.playSound(p.getLocation(), Sound.BLOCK_NOTE_BLOCK_PLING, 1.0F, 0.5F);
            }
        }
    }

    private FlorestRollback getFlorestRollback() {
        Plugin plugin = Bukkit.getPluginManager().getPlugin("FlorestRollback");
        if (!(plugin instanceof FlorestRollback api)) return null;
        return api.isEnabled() ? api : null;
    }
}