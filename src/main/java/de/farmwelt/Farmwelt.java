package de.farmwelt;

import org.bukkit.Bukkit;
import org.bukkit.GameRule;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.WorldBorder;
import org.bukkit.WorldCreator;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.Stream;

public class Farmwelt extends JavaPlugin implements Listener, TabExecutor {

    private static final String TITLE_MAIN = "§2§lFarmwelt §8» §7Auswahl";
    private static final String TITLE_DIM = "§2§lFarmwelt §8» §7Dimension wählen";

    private static final int SLOT_LEFT = 11;
    private static final int SLOT_CENTER = 13;
    private static final int SLOT_RIGHT = 15;
    private static final int SLOT_BOTTOM = 22;

    /** Blöcke, auf/in denen man nicht landen soll. */
    private static final Set<Material> UNSAFE = EnumSet.of(
            Material.CACTUS, Material.MAGMA_BLOCK, Material.CAMPFIRE, Material.SOUL_CAMPFIRE,
            Material.FIRE, Material.SOUL_FIRE, Material.SWEET_BERRY_BUSH, Material.WITHER_ROSE,
            Material.POINTED_DRIPSTONE, Material.POWDER_SNOW, Material.COBWEB);

    private enum Kind { MAIN, DIMENSION }

    /** Markiert unsere Menüs, damit wir Klicks darin abbrechen können. */
    private static class GuiHolder implements InventoryHolder {
        final Kind kind;
        Inventory inv;

        GuiHolder(Kind kind) {
            this.kind = kind;
        }

        @Override
        public Inventory getInventory() {
            return inv;
        }
    }

    private final Random random = new Random();
    private final Set<UUID> searching = new HashSet<>();

    private String overName;
    private String netherName;
    private String mainWorldName;
    private boolean createIfMissing;
    private int radius;
    private int netherRadius;
    private int minRadius;
    private int maxTries;

    private boolean respawnInFarm;
    private boolean resetEnabled;
    private int resetInterval;

    private long nextReset;
    private long lastReset;
    private long lastWarn = -1;
    private boolean resetting = false;
    private File stateFile;

    // PvP-Welt
    private boolean pvpEnabled;
    private String pvpName;
    private int pvpBorder;
    private boolean pvpRespawnMain;
    private int pvpProtectSeconds;
    private List<String> pvpEnterCommands;
    private List<String> pvpLeaveCommands;
    private final Map<UUID, Long> protectUntil = new HashMap<>();

    // /pvptoggle in der Hauptwelt
    private boolean toggleEnabled;
    private boolean toggleDefaultOn;
    private int toggleCooldown;
    private final Set<UUID> pvpOn = new HashSet<>();
    private final Set<UUID> pvpOff = new HashSet<>();
    private final Map<UUID, Long> lastCombat = new HashMap<>();
    private final Map<UUID, Long> lastToggle = new HashMap<>();
    private File pvpFile;
    private Graves graves;

    // ------------------------------------------------------------------
    // Start
    // ------------------------------------------------------------------

    @Override
    public void onEnable() {
        saveDefaultConfig();

        overName = getConfig().getString("worlds.overworld",
                getConfig().getString("farm-world.name", "farmwelt"));
        netherName = getConfig().getString("worlds.nether", "farmwelt_nether");
        mainWorldName = getConfig().getString("main-world", "");
        createIfMissing = getConfig().getBoolean("create-if-missing",
                getConfig().getBoolean("farm-world.create-if-missing", true));
        radius = Math.max(50, getConfig().getInt("random-tp.radius", 3000));
        netherRadius = Math.max(50, getConfig().getInt("random-tp.nether-radius", 1000));
        minRadius = Math.max(0, getConfig().getInt("random-tp.min-radius", 100));
        maxTries = Math.max(5, getConfig().getInt("random-tp.max-tries", 40));

        respawnInFarm = getConfig().getBoolean("respawn-in-farm-world", true);
        resetEnabled = getConfig().getBoolean("reset.enabled", true);
        resetInterval = Math.max(1, getConfig().getInt("reset.interval-minutes", 30));

        pvpEnabled = getConfig().getBoolean("pvp-world.enabled", true);
        pvpName = getConfig().getString("pvp-world.name", "pvpwelt");
        pvpBorder = Math.max(0, getConfig().getInt("pvp-world.border-size", 600));
        pvpRespawnMain = !"pvp".equalsIgnoreCase(getConfig().getString("pvp-world.respawn-at", "main"));
        pvpProtectSeconds = Math.max(0, getConfig().getInt("pvp-world.spawn-protection-seconds", 5));
        pvpEnterCommands = getConfig().getStringList("pvp-world.enter-commands");
        pvpLeaveCommands = getConfig().getStringList("pvp-world.leave-commands");

        toggleEnabled = getConfig().getBoolean("pvp-toggle.enabled", true);
        toggleDefaultOn = getConfig().getBoolean("pvp-toggle.default-on", false);
        toggleCooldown = Math.max(0, getConfig().getInt("pvp-toggle.cooldown-seconds", 15));
        pvpFile = new File(getDataFolder(), "pvp.yml");
        if (pvpFile.exists()) {
            YamlConfiguration py = YamlConfiguration.loadConfiguration(pvpFile);
            for (String id : py.getStringList("on")) addUuid(pvpOn, id);
            for (String id : py.getStringList("off")) addUuid(pvpOff, id);
        }

        stateFile = new File(getDataFolder(), "state.yml");
        if (stateFile.exists()) {
            lastReset = YamlConfiguration.loadConfiguration(stateFile).getLong("last-reset", 0L);
        }

        Bukkit.getPluginManager().registerEvents(this, this);
        graves = new Graves(this);
        graves.enable();
        if (getCommand("grab") != null) getCommand("grab").setExecutor(this);
        Objects.requireNonNull(getCommand("farmwelt")).setExecutor(this);
        if (getCommand("pvp") != null) getCommand("pvp").setExecutor(this);
        if (getCommand("pvptoggle") != null) {
            getCommand("pvptoggle").setExecutor(this);
            getCommand("pvptoggle").setTabCompleter(this);
        }

        // Farmwelten nach dem Start laden bzw. erstellen
        Bukkit.getScheduler().runTask(this, () -> {
            World over = loadWorld(overName, World.Environment.NORMAL);
            World nether = loadWorld(netherName, World.Environment.NETHER);
            getLogger().info("Overworld '" + overName + "': " + (over != null ? "bereit" : "fehlt"));
            getLogger().info("Nether '" + netherName + "': " + (nether != null ? "bereit" : "fehlt"));
            if (pvpEnabled) {
                World pvp = loadPvpWorld();
                getLogger().info("PvP-Welt '" + pvpName + "': " + (pvp != null ? "bereit" : "fehlt"));
            }
        });

        // Reset-Timer: prüft jede Sekunde
        computeNextReset();
        Bukkit.getScheduler().runTaskTimer(this, this::tick, 20L, 20L);
        if (resetEnabled) {
            getLogger().info("Farmwelt-Reset alle " + resetInterval + " Minuten aktiv.");
        }
    }

    @Override
    public void onDisable() {
        if (graves != null) graves.disable();
    }

    // ------------------------------------------------------------------
    // Welten
    // ------------------------------------------------------------------

    private World loadWorld(String name, World.Environment env) {
        return loadWorld(name, env, createIfMissing);
    }

    /** Lädt eine Welt oder erstellt sie, falls sie fehlt (und es erlaubt ist). */
    private World loadWorld(String name, World.Environment env, boolean create) {
        World w = Bukkit.getWorld(name);
        if (w != null) return w;

        boolean folderExists = new File(Bukkit.getWorldContainer(), name).exists();
        if (!folderExists && !create) return null;

        w = new WorldCreator(name).environment(env).createWorld();
        if (w != null && !folderExists) placeSpawn(w); // neue Welt bekommt einen sicheren Spawn
        return w;
    }

    World getMainWorld() {
        if (mainWorldName != null && !mainWorldName.isEmpty()) {
            World w = Bukkit.getWorld(mainWorldName);
            if (w != null) return w;
        }
        return Bukkit.getWorlds().get(0);
    }

    private boolean isFarmWorld(World w) {
        return w.getName().equals(overName) || w.getName().equals(netherName);
    }

    private int countPlayers(String worldName) {
        World w = Bukkit.getWorld(worldName);
        return w == null ? 0 : w.getPlayers().size();
    }

    private String fmt(int n) {
        return String.format(Locale.GERMANY, "%,d", n);
    }

    /** Spawn der Welt (Mitte des Blocks). */
    private Location spawnLocation(World w) {
        return w.getSpawnLocation().add(0.5, 0, 0.5);
    }

    /** Setzt den Welt-Spawn auf einen sicheren Platz nahe der Mitte. */
    private void placeSpawn(World w) {
        boolean nether = w.getEnvironment() == World.Environment.NETHER;
        Location c = w.getWorldBorder().getCenter();
        for (int i = 0; i < 60; i++) {
            int range = i == 0 ? 0 : 8 + i * 2;
            int x = c.getBlockX() + (range == 0 ? 0 : random.nextInt(range * 2 + 1) - range);
            int z = c.getBlockZ() + (range == 0 ? 0 : random.nextInt(range * 2 + 1) - range);
            Block ground = nether ? findNetherGround(w, x, z) : findSurfaceGround(w, x, z);
            if (ground != null) {
                w.setSpawnLocation(ground.getX(), ground.getY() + 1, ground.getZ());
                return;
            }
        }
    }

    // ------------------------------------------------------------------
    // Automatischer Reset
    // ------------------------------------------------------------------

    private void computeNextReset() {
        long period = resetInterval * 60_000L;
        long now = System.currentTimeMillis();
        nextReset = (now / period + 1) * period; // feste Zeitpunkte, z. B. :00 und :30
    }

    private String nextResetText() {
        if (!resetEnabled) return "aus";
        if (resetting) return "läuft gerade";
        long secs = Math.max(0, (nextReset - System.currentTimeMillis()) / 1000);
        return (secs / 60) + " Min " + (secs % 60) + " Sek";
    }

    private void tick() {
        if (!resetEnabled || resetting) return;

        long secs = (nextReset - System.currentTimeMillis() + 999) / 1000;
        if (secs <= 0) {
            computeNextReset();
            lastWarn = -1;
            startReset();
            return;
        }
        if (secs == lastWarn) return;
        if (secs == 60 || secs == 30 || secs == 10 || secs <= 5) {
            lastWarn = secs;
            warn(secs);
        }
    }

    private List<Player> farmPlayers() {
        List<Player> list = new ArrayList<>();
        for (String name : List.of(overName, netherName)) {
            World w = Bukkit.getWorld(name);
            if (w != null) list.addAll(w.getPlayers());
        }
        return list;
    }

    private void warn(long secs) {
        String text = secs >= 60 ? "1 Minute" : secs + (secs == 1 ? " Sekunde" : " Sekunden");
        String msg = "§c§l⚠ §eDie Farmwelt wird in §6" + text + " §ezurückgesetzt!";

        if (secs == 60) {
            Bukkit.broadcastMessage(msg + " §7Bring dein Zeug in Sicherheit.");
            return;
        }
        for (Player p : farmPlayers()) {
            p.sendMessage(msg);
            p.playSound(p.getLocation(), Sound.UI_BUTTON_CLICK, 0.8f, 1f);
            if (secs <= 5) {
                p.sendTitle("§c§l" + secs, "§eFarmwelt wird zurückgesetzt", 0, 25, 5);
            }
        }
    }

    /** Teleportiert alle Spieler heraus, löscht die Farmwelten und erstellt sie neu. */
    private void startReset() {
        if (resetting) return;

        World main = getMainWorld();
        if (main.getName().equals(overName) || main.getName().equals(netherName)) {
            getLogger().warning("Reset abgebrochen: Die Hauptwelt darf keine Farmwelt sein.");
            return;
        }

        Map<String, World.Environment> targets = new LinkedHashMap<>();
        targets.put(overName, World.Environment.NORMAL);
        targets.put(netherName, World.Environment.NETHER);

        resetting = true;
        searching.clear();

        Location mainSpawn = spawnLocation(main);
        List<String> unloaded = new ArrayList<>();
        List<File> folders = new ArrayList<>();
        boolean failed = false;

        for (Map.Entry<String, World.Environment> e : targets.entrySet()) {
            File folder = new File(Bukkit.getWorldContainer(), e.getKey());
            World w = Bukkit.getWorld(e.getKey());
            if (w != null) {
                for (Player p : new ArrayList<>(w.getPlayers())) {
                    p.teleport(mainSpawn);
                    p.sendMessage("§eDie Farmwelt wird jetzt zurückgesetzt. Du wurdest zur Hauptwelt teleportiert.");
                }
                folder = w.getWorldFolder();
                if (!Bukkit.unloadWorld(w, false)) {
                    failed = true;
                    break;
                }
                unloaded.add(e.getKey());
            }
            folders.add(folder);
        }

        if (failed) {
            getLogger().warning("Reset fehlgeschlagen: Eine Farmwelt konnte nicht entladen werden.");
            for (String n : unloaded) loadWorld(n, targets.get(n), true);
            resetting = false;
            return;
        }

        Bukkit.getScheduler().runTaskAsynchronously(this, () -> {
            for (File f : folders) deleteRecursively(f);
            Bukkit.getScheduler().runTask(this, this::finishReset);
        });
    }

    private void finishReset() {
        // Neuer Ordner = neue Welt mit neuem zufälligem Seed
        loadWorld(overName, World.Environment.NORMAL, true);
        loadWorld(netherName, World.Environment.NETHER, true);

        lastReset = System.currentTimeMillis();
        saveState();
        resetting = false;

        Bukkit.broadcastMessage("§a§l✔ §eDie Farmwelt wurde zurückgesetzt und ist wieder offen! §7Nächster Reset in "
                + nextResetText() + ".");
    }

    private void deleteRecursively(File folder) {
        if (!folder.exists()) return;
        try (Stream<Path> walk = Files.walk(folder.toPath())) {
            walk.sorted(Comparator.reverseOrder()).forEach(path -> path.toFile().delete());
        } catch (IOException ex) {
            getLogger().warning("Konnte Ordner nicht vollständig löschen: " + ex.getMessage());
        }
    }

    private void saveState() {
        YamlConfiguration y = new YamlConfiguration();
        y.set("last-reset", lastReset);
        try {
            getDataFolder().mkdirs();
            y.save(stateFile);
        } catch (IOException ex) {
            getLogger().warning("Konnte state.yml nicht speichern: " + ex.getMessage());
        }
    }

    // ------------------------------------------------------------------
    // PvP-Welt: PvP ist immer an, wer stirbt verliert seinen Loot, Gegner können ihn aufsammeln
    // ------------------------------------------------------------------

    boolean isPvpWorld(World w) {
        return pvpEnabled && w != null && w.getName().equals(pvpName);
    }

    /** Lädt (oder erstellt) die PvP-Welt und setzt PvP an, Behalten des Inventars aus und die Weltgrenze. */
    private World loadPvpWorld() {
        World w = loadWorld(pvpName, World.Environment.NORMAL, true);
        if (w == null) return null;
        w.setPVP(true);
        w.setGameRule(GameRule.KEEP_INVENTORY, false);
        if (pvpBorder > 0 && w.getWorldBorder().getSize() != pvpBorder) {
            w.getWorldBorder().setCenter(w.getSpawnLocation());
            w.getWorldBorder().setSize(pvpBorder);
        }
        return w;
    }

    private void runCommands(List<String> commands, Player p) {
        for (String c : commands) {
            if (c == null || c.isBlank()) continue;
            Bukkit.dispatchCommand(Bukkit.getConsoleSender(), c.replace("{player}", p.getName()));
        }
    }

    private void protect(Player p) {
        if (pvpProtectSeconds > 0) protectUntil.put(p.getUniqueId(), System.currentTimeMillis() + pvpProtectSeconds * 1000L);
    }

    private void goToPvp(Player player) {
        if (!pvpEnabled) {
            player.sendMessage("\u00a7cDie PvP-Welt ist ausgeschaltet.");
            return;
        }
        World w = loadPvpWorld();
        if (w == null) {
            player.sendMessage("\u00a7cDie PvP-Welt konnte nicht geladen werden. Sag einem Admin Bescheid!");
            return;
        }
        if (player.getWorld().equals(w)) {
            player.sendMessage("\u00a7eDu bist bereits in der PvP-Welt.");
            return;
        }
        player.teleport(spawnLocation(w));
        protect(player);
        player.playSound(player.getLocation(), Sound.ENTITY_ENDERMAN_TELEPORT, 1f, 1f);
    }

    @EventHandler
    public void onWorldChange(PlayerChangedWorldEvent event) {
        Player p = event.getPlayer();
        boolean to = isPvpWorld(p.getWorld());
        boolean from = isPvpWorld(event.getFrom());
        if (to && !from) {
            p.sendMessage("\u00a7c\u00a7l\u2694 PvP-Welt \u00a77- PvP ist jetzt \u00a7cAN\u00a77. Wenn du stirbst, verlierst du deinen "
                    + "gesamten Loot und \u00a7cGegner k\u00f6nnen ihn aufsammeln\u00a77!");
            if (pvpProtectSeconds > 0) p.sendMessage("\u00a77Du hast \u00a7f" + pvpProtectSeconds + " Sekunden \u00a77Schutz.");
            p.sendTitle("\u00a7c\u00a7l\u2694 PvP-Welt", "\u00a77PvP ist an \u2013 Loot geht beim Tod verloren", 5, 40, 10);
            runCommands(pvpEnterCommands, p);
        } else if (from && !to) {
            protectUntil.remove(p.getUniqueId());
            p.sendMessage("\u00a7aDu hast die PvP-Welt verlassen.");
            runCommands(pvpLeaveCommands, p);
        }
    }

    /** Tod in der PvP-Welt: Inventar und XP werden immer fallen gelassen. */
    @EventHandler(priority = EventPriority.HIGH)
    public void onPvpDeath(PlayerDeathEvent event) {
        Player p = event.getEntity();
        if (!isPvpWorld(p.getWorld())) return;
        protectUntil.remove(p.getUniqueId());

        if (event.getKeepInventory()) {
            // Falls eine andere Einstellung das Inventar behalten würde: trotzdem fallen lassen
            event.setKeepInventory(false);
            List<ItemStack> drops = event.getDrops();
            drops.clear();
            for (ItemStack it : p.getInventory().getContents()) {
                if (it != null && !it.getType().isAir()) drops.add(it);
            }
            p.getInventory().clear();
        }
        if (event.getKeepLevel()) {
            event.setKeepLevel(false);
            event.setDroppedExp(Math.min(100, p.getLevel() * 7));
            event.setNewLevel(0);
            event.setNewExp(0);
            event.setNewTotalExp(0);
        }
    }

    /** Kurzer Schutz nach dem Betreten oder Respawn gegen Spawnkill. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPvpDamage(EntityDamageEvent event) {
        if (!(event.getEntity() instanceof Player p) || protectUntil.isEmpty()) return;
        Long until = protectUntil.get(p.getUniqueId());
        if (until == null) return;
        if (System.currentTimeMillis() >= until || !isPvpWorld(p.getWorld())) {
            protectUntil.remove(p.getUniqueId());
            return;
        }
        event.setCancelled(true);
    }

    /** Wer selbst angreift, verliert den Schutz. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPvpAttack(EntityDamageByEntityEvent event) {
        if (protectUntil.isEmpty() || !(event.getDamager() instanceof Player p)) return;
        if (protectUntil.remove(p.getUniqueId()) != null) p.sendMessage("\u00a7eDein Schutz ist beendet.");
    }

    @EventHandler
    public void onPvpQuit(org.bukkit.event.player.PlayerQuitEvent event) {
        lastCombat.remove(event.getPlayer().getUniqueId());
        lastToggle.remove(event.getPlayer().getUniqueId());
        protectUntil.remove(event.getPlayer().getUniqueId());
    }

    // ------------------------------------------------------------------
    // /pvptoggle: persönliches PvP in der Hauptwelt (beide Spieler müssen PvP an haben)
    // ------------------------------------------------------------------

    private static void addUuid(Set<UUID> set, String id) {
        try {
            set.add(UUID.fromString(id));
        } catch (IllegalArgumentException ignored) {
            // ungültiger Eintrag
        }
    }

    private boolean hasPvp(UUID id) {
        if (pvpOn.contains(id)) return true;
        if (pvpOff.contains(id)) return false;
        return toggleDefaultOn;
    }

    private void savePvp() {
        YamlConfiguration y = new YamlConfiguration();
        List<String> on = new ArrayList<>();
        List<String> off = new ArrayList<>();
        for (UUID id : pvpOn) on.add(id.toString());
        for (UUID id : pvpOff) off.add(id.toString());
        y.set("on", on);
        y.set("off", off);
        try {
            getDataFolder().mkdirs();
            y.save(pvpFile);
        } catch (IOException ex) {
            getLogger().warning("Konnte pvp.yml nicht speichern: " + ex.getMessage());
        }
    }

    private void togglePvp(Player p, String arg) {
        if (!toggleEnabled) {
            p.sendMessage("\u00a7cPvP-Umschalten ist ausgeschaltet.");
            return;
        }
        if (isPvpWorld(p.getWorld())) {
            p.sendMessage("\u00a7cIn der PvP-Welt ist PvP immer an.");
            return;
        }
        if (!p.getWorld().equals(getMainWorld())) {
            p.sendMessage("\u00a7c/pvptoggle geht nur in der Hauptwelt.");
            return;
        }
        UUID id = p.getUniqueId();
        boolean now = hasPvp(id);
        boolean target = arg == null ? !now : arg.equalsIgnoreCase("on");
        if (target == now) {
            p.sendMessage("\u00a77PvP ist bereits " + (now ? "\u00a7cAN" : "\u00a7aAUS") + "\u00a77.");
            return;
        }

        long nowMs = System.currentTimeMillis();
        Long combat = lastCombat.get(id);
        if (!target && combat != null && nowMs - combat < toggleCooldown * 1000L) {
            p.sendMessage("\u00a7cDu kannst PvP erst \u00a7f" + ((toggleCooldown * 1000L - (nowMs - combat) + 999) / 1000)
                    + " Sekunden \u00a7cnach einem Kampf ausschalten.");
            return;
        }
        Long last = lastToggle.get(id);
        if (last != null && nowMs - last < 3000L) {
            p.sendMessage("\u00a7cBitte warte kurz.");
            return;
        }
        lastToggle.put(id, nowMs);

        pvpOn.remove(id);
        pvpOff.remove(id);
        if (target) pvpOn.add(id);
        else pvpOff.add(id);
        savePvp();

        if (target) {
            p.sendMessage("\u00a7c\u2694 PvP ist jetzt \u00a7lAN\u00a7c. Du kannst angegriffen werden und andere mit PvP angreifen.");
        } else {
            p.sendMessage("\u00a7a\u2714 PvP ist jetzt \u00a7lAUS\u00a7a. Du kannst niemanden angreifen und niemand kann dich angreifen.");
        }
        p.playSound(p.getLocation(), Sound.UI_BUTTON_CLICK, 0.7f, target ? 0.8f : 1.3f);
    }

    /** Schaden zwischen Spielern in der Hauptwelt nur, wenn beide PvP an haben. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onMainPvp(EntityDamageByEntityEvent event) {
        if (!toggleEnabled || !(event.getEntity() instanceof Player victim)) return;
        if (!victim.getWorld().equals(getMainWorld()) || isPvpWorld(victim.getWorld())) return;

        Player attacker = null;
        if (event.getDamager() instanceof Player a) attacker = a;
        else if (event.getDamager() instanceof Projectile pr && pr.getShooter() instanceof Player a) attacker = a;
        if (attacker == null || attacker.equals(victim)) return;

        if (!hasPvp(attacker.getUniqueId()) || !hasPvp(victim.getUniqueId())) {
            event.setCancelled(true);
            final Player at = attacker;
            boolean self = !hasPvp(at.getUniqueId());
            at.spigot().sendMessage(net.md_5.bungee.api.ChatMessageType.ACTION_BAR,
                    net.md_5.bungee.api.chat.TextComponent.fromLegacyText(self
                            ? "\u00a7cDein PvP ist aus. \u00a77/pvptoggle"
                            : "\u00a7c" + victim.getName() + " hat PvP aus."));
            return;
        }
        long now = System.currentTimeMillis();
        lastCombat.put(attacker.getUniqueId(), now);
        lastCombat.put(victim.getUniqueId(), now);
    }

    // ------------------------------------------------------------------
    // Respawn und Join in der Farmwelt
    // ------------------------------------------------------------------

    /** Wer in einer Farmwelt stirbt (ohne Bett), startet am Spawn der Farmwelt. */
    @EventHandler
    public void onRespawn(PlayerRespawnEvent event) {
        if (isPvpWorld(event.getPlayer().getWorld()) && !event.isBedSpawn() && !event.isAnchorSpawn()) {
            World target = pvpRespawnMain ? getMainWorld() : Bukkit.getWorld(pvpName);
            if (target != null) {
                event.setRespawnLocation(spawnLocation(target));
                if (!pvpRespawnMain) protect(event.getPlayer());
            }
            return;
        }
        if (!respawnInFarm || resetting) return;
        if (event.isBedSpawn() || event.isAnchorSpawn()) return;
        if (!isFarmWorld(event.getPlayer().getWorld())) return;

        World over = Bukkit.getWorld(overName);
        if (over != null) event.setRespawnLocation(spawnLocation(over));
    }

    /** Wer in einer alten, inzwischen zurückgesetzten Farmwelt ausgeloggt hat, wird zum Spawn gebracht. */
    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Player p = event.getPlayer();
        World w = p.getWorld();
        if (!isFarmWorld(w)) return;

        Block feet = p.getLocation().getBlock();
        boolean stuck = !feet.isPassable() || !feet.getRelative(BlockFace.UP).isPassable();
        boolean outdated = p.getLastPlayed() > 0 && p.getLastPlayed() < lastReset;

        if (stuck || outdated) {
            Bukkit.getScheduler().runTaskLater(this, () -> {
                if (!p.isOnline()) return;
                p.teleport(spawnLocation(w));
                p.sendMessage("§eDie Farmwelt wurde zurückgesetzt. Du wurdest zum Spawn gebracht.");
            }, 5L);
        }
    }

    // ------------------------------------------------------------------
    // Menüs
    // ------------------------------------------------------------------

    private ItemStack item(Material mat, String name, String... lore) {
        ItemStack it = new ItemStack(mat);
        ItemMeta meta = it.getItemMeta();
        meta.setDisplayName(name);
        if (lore.length > 0) meta.setLore(Arrays.asList(lore));
        it.setItemMeta(meta);
        return it;
    }

    private Inventory createMenu(Kind kind, String title) {
        GuiHolder holder = new GuiHolder(kind);
        Inventory inv = Bukkit.createInventory(holder, 27, Pack.title(this, 27, title));
        holder.inv = inv;
        ItemStack filler = Pack.hide(this, item(Material.GRAY_STAINED_GLASS_PANE, " "));
        for (int i = 0; i < inv.getSize(); i++) inv.setItem(i, filler);
        return inv;
    }

    /** Hauptmenü: Farmwelt oder Hauptwelt. */
    private void openGui(Player player) {
        Inventory inv = createMenu(Kind.MAIN, TITLE_MAIN);

        int online = countPlayers(overName) + countPlayers(netherName);
        boolean inMain = player.getWorld().equals(getMainWorld());

        inv.setItem(SLOT_LEFT, item(Material.GRASS_BLOCK, "§a§lFarmwelt",
                "§7Wähle zwischen Overworld und Nether",
                "§7oder gehe zum Spawn der Farmwelt.",
                " ",
                "§7Spieler in den Farmwelten: §f" + online,
                "§7Nächster Reset in: §f" + nextResetText(),
                " ",
                "§eKlicke zum Auswählen"));

        if (pvpEnabled) {
            inv.setItem(SLOT_CENTER, item(Material.DIAMOND_SWORD, "§c§lPvP-Welt",
                    "§7Kampfwelt: PvP ist immer an.",
                    "§cWenn du stirbst, verlierst du",
                    "§cdeinen gesamten Loot!",
                    "§7Gegner können ihn aufsammeln.",
                    " ",
                    "§7Spieler dort: §f" + countPlayers(pvpName),
                    " ",
                    "§eKlicke zum Betreten"));
        }

        inv.setItem(SLOT_RIGHT, item(Material.RED_BED, "§e§lZurück zur Hauptwelt",
                "§7Kehre zum Spawn der",
                "§7Hauptwelt zurück.",
                " ",
                inMain ? "§cDu bist bereits hier." : "§eKlicke zum Teleportieren"));

        inv.setItem(SLOT_BOTTOM, item(Material.BARRIER, "§cSchließen"));

        player.openInventory(inv);
        player.playSound(player.getLocation(), Sound.BLOCK_CHEST_OPEN, 0.6f, 1.2f);
    }

    /** Untermenü: Overworld, Spawn oder Nether. */
    private void openDimensionGui(Player player) {
        Inventory inv = createMenu(Kind.DIMENSION, TITLE_DIM);

        inv.setItem(SLOT_LEFT, item(Material.GRASS_BLOCK, "§a§lOverworld",
                "§7Zufälliger Teleport in die",
                "§7Overworld-Farmwelt.",
                " ",
                "§7Umkreis: §f" + fmt(radius) + " Blöcke",
                "§7Spieler dort: §f" + countPlayers(overName),
                "§7Nächster Reset in: §f" + nextResetText(),
                " ",
                "§eKlicke zum Teleportieren"));

        inv.setItem(SLOT_CENTER, item(Material.COMPASS, "§b§lFarmwelt-Spawn",
                "§7Teleportiert dich zum Spawn",
                "§7der Overworld-Farmwelt.",
                "§7(ohne Zufall)",
                " ",
                "§eKlicke zum Teleportieren"));

        inv.setItem(SLOT_RIGHT, item(Material.NETHERRACK, "§c§lNether",
                "§7Zufälliger Teleport in die",
                "§7Nether-Farmwelt.",
                " ",
                "§7Umkreis: §f" + fmt(netherRadius) + " Blöcke",
                "§7Spieler dort: §f" + countPlayers(netherName),
                "§7Nächster Reset in: §f" + nextResetText(),
                "§cAchtung: Lava und gefährliche Mobs!",
                " ",
                "§eKlicke zum Teleportieren"));

        inv.setItem(SLOT_BOTTOM, item(Material.ARROW, "§7« Zurück"));

        player.openInventory(inv);
        player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.6f, 1.2f);
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onClick(InventoryClickEvent event) {
        if (!(event.getInventory().getHolder() instanceof GuiHolder holder)) return;
        event.setCancelled(true);

        if (!(event.getWhoClicked() instanceof Player player)) return;
        if (event.getClickedInventory() != event.getInventory()) return;

        int slot = event.getRawSlot();

        if (holder.kind == Kind.MAIN) {
            if (slot == SLOT_LEFT) {
                Bukkit.getScheduler().runTask(this, () -> openDimensionGui(player));
            } else if (slot == SLOT_CENTER && pvpEnabled) {
                Bukkit.getScheduler().runTask(this, () -> {
                    player.closeInventory();
                    goToPvp(player);
                });
            } else if (slot == SLOT_RIGHT) {
                Bukkit.getScheduler().runTask(this, () -> {
                    player.closeInventory();
                    goToMain(player);
                });
            } else if (slot == SLOT_BOTTOM) {
                Bukkit.getScheduler().runTask(this, player::closeInventory);
            }
        } else {
            if (slot == SLOT_LEFT) {
                Bukkit.getScheduler().runTask(this, () -> {
                    player.closeInventory();
                    startRandomTeleport(player, overName, World.Environment.NORMAL, "Overworld");
                });
            } else if (slot == SLOT_CENTER) {
                Bukkit.getScheduler().runTask(this, () -> {
                    player.closeInventory();
                    goToFarmSpawn(player);
                });
            } else if (slot == SLOT_RIGHT) {
                Bukkit.getScheduler().runTask(this, () -> {
                    player.closeInventory();
                    startRandomTeleport(player, netherName, World.Environment.NETHER, "Nether");
                });
            } else if (slot == SLOT_BOTTOM) {
                Bukkit.getScheduler().runTask(this, () -> openGui(player));
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onDrag(InventoryDragEvent event) {
        if (event.getInventory().getHolder() instanceof GuiHolder) {
            event.setCancelled(true);
        }
    }

    // ------------------------------------------------------------------
    // Teleport
    // ------------------------------------------------------------------

    private void goToMain(Player player) {
        World w = getMainWorld();
        if (player.getWorld().equals(w)) {
            player.sendMessage("§eDu bist bereits in der Hauptwelt.");
            return;
        }
        player.teleport(spawnLocation(w));
        player.playSound(player.getLocation(), Sound.ENTITY_ENDERMAN_TELEPORT, 1f, 1f);
        player.sendMessage("§aDu wurdest zur §eHauptwelt §ateleportiert.");
    }

    private void goToFarmSpawn(Player player) {
        if (resetting) {
            player.sendMessage("§cDie Farmwelt wird gerade zurückgesetzt. Bitte warte einen Moment.");
            return;
        }
        World w = loadWorld(overName, World.Environment.NORMAL);
        if (w == null) {
            player.sendMessage("§cDie Farmwelt konnte nicht geladen werden. Sag einem Admin Bescheid!");
            return;
        }
        player.teleport(spawnLocation(w));
        player.playSound(player.getLocation(), Sound.ENTITY_ENDERMAN_TELEPORT, 1f, 1f);
        player.sendMessage("§aDu wurdest zum Spawn der §2Farmwelt §ateleportiert.");
    }

    private void startRandomTeleport(Player player, String worldName, World.Environment env, String label) {
        if (resetting) {
            player.sendMessage("§cDie Farmwelt wird gerade zurückgesetzt. Bitte warte einen Moment.");
            return;
        }
        World world = loadWorld(worldName, env);
        if (world == null) {
            player.sendMessage("§cDie Welt konnte nicht geladen werden. Sag einem Admin Bescheid!");
            return;
        }
        if (!searching.add(player.getUniqueId())) {
            player.sendMessage("§cDu wirst bereits teleportiert.");
            return;
        }
        player.sendMessage("§7Suche einen sicheren Platz in der §f" + label + "§7 ...");
        randomTeleport(player, world, label, 1);
    }

    /** Jeder Versuch läuft in einem eigenen Tick, damit der Server nicht hängt. */
    private void randomTeleport(Player player, World world, String label, int attempt) {
        UUID id = player.getUniqueId();
        if (!player.isOnline() || resetting || Bukkit.getWorld(world.getName()) != world) {
            searching.remove(id);
            return;
        }

        Location spot = findSpot(world);
        if (spot != null) {
            searching.remove(id);
            spot.setYaw(player.getLocation().getYaw());
            spot.setPitch(player.getLocation().getPitch());
            player.teleport(spot);
            player.playSound(player.getLocation(), Sound.ENTITY_ENDERMAN_TELEPORT, 1f, 1f);
            player.sendMessage("§aDu wurdest zufällig in die §2" + label + " §ateleportiert! §7(X: "
                    + spot.getBlockX() + ", Z: " + spot.getBlockZ() + ")");
            player.sendTitle("§a§lViel Erfolg!", "§7Farmwelt: " + label, 5, 30, 10);
            return;
        }

        if (attempt >= maxTries) {
            searching.remove(id);
            player.sendMessage("§cEs wurde kein sicherer Platz gefunden. Versuche es bitte nochmal.");
            return;
        }

        Bukkit.getScheduler().runTaskLater(this, () -> randomTeleport(player, world, label, attempt + 1), 1L);
    }

    /** Sucht einen zufälligen, sicheren Platz. Gibt null zurück, wenn dieser Versuch scheitert. */
    private Location findSpot(World world) {
        WorldBorder border = world.getWorldBorder();
        Location center = border.getCenter();
        boolean nether = world.getEnvironment() == World.Environment.NETHER;

        double max = nether ? netherRadius : radius;
        max = Math.max(1, Math.min(max, border.getSize() / 2 - 16));
        double min = Math.min(minRadius, max / 2);

        double angle = random.nextDouble() * Math.PI * 2;
        double dist = min + random.nextDouble() * (max - min);
        int x = (int) Math.floor(center.getX() + Math.cos(angle) * dist);
        int z = (int) Math.floor(center.getZ() + Math.sin(angle) * dist);

        Block ground = nether ? findNetherGround(world, x, z) : findSurfaceGround(world, x, z);
        if (ground == null) return null;

        Location loc = ground.getLocation().add(0.5, 1, 0.5);
        if (!border.isInside(loc)) return null;
        return loc;
    }

    private Block findSurfaceGround(World world, int x, int z) {
        Block b = world.getHighestBlockAt(x, z);
        if (b.getY() <= world.getMinHeight()) return null;
        return isSafeSpot(b) ? b : null;
    }

    /** Im Nether gibt es eine Decke, deshalb suchen wir von oben nach unten einen freien Boden. */
    private Block findNetherGround(World world, int x, int z) {
        for (int y = 120; y > 33; y--) {
            Block b = world.getBlockAt(x, y, z);
            if (isSafeSpot(b)) return b;
        }
        return null;
    }

    /** Prüft, ob man auf diesem Block sicher stehen kann. */
    private boolean isSafeSpot(Block ground) {
        Material m = ground.getType();
        if (!m.isSolid() || UNSAFE.contains(m) || Tag.LEAVES.isTagged(m)) return false;

        Block feet = ground.getRelative(BlockFace.UP);
        Block head = feet.getRelative(BlockFace.UP);
        if (!feet.isPassable() || feet.isLiquid() || UNSAFE.contains(feet.getType())) return false;
        if (!head.isPassable() || head.isLiquid() || UNSAFE.contains(head.getType())) return false;

        BlockFace[] sides = {BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST};
        for (BlockFace f : sides) {
            if (feet.getRelative(f).getType() == Material.LAVA) return false;
            if (ground.getRelative(f).getType() == Material.LAVA) return false;
        }
        return true;
    }

    // ------------------------------------------------------------------
    // Befehl: /farmwelt   und   /farmwelt reset
    // ------------------------------------------------------------------

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (cmd.getName().equalsIgnoreCase("grab")) {
            return graves.command(sender, args);
        }
        if (cmd.getName().equalsIgnoreCase("pvptoggle")) {
            if (!(sender instanceof Player p)) {
                sender.sendMessage("Nur Spieler können PvP umschalten.");
                return true;
            }
            if (!p.hasPermission("farmwelt.use")) {
                p.sendMessage("§cDazu hast du keine Berechtigung.");
                return true;
            }
            String a = args.length > 0 ? args[0].toLowerCase() : null;
            if (a != null && !a.equals("on") && !a.equals("off")) {
                p.sendMessage("§cBenutzung: /pvptoggle [on|off]");
                return true;
            }
            togglePvp(p, a);
            return true;
        }
        if (cmd.getName().equalsIgnoreCase("pvp")) {
            if (!(sender instanceof Player p)) {
                sender.sendMessage("Nur Spieler können die PvP-Welt betreten.");
                return true;
            }
            if (!p.hasPermission("farmwelt.use")) {
                p.sendMessage("§cDazu hast du keine Berechtigung.");
                return true;
            }
            goToPvp(p);
            return true;
        }
        if (args.length >= 1 && args[0].equalsIgnoreCase("reset")) {
            if (!sender.hasPermission("farmwelt.admin")) {
                sender.sendMessage("§cDazu hast du keine Berechtigung.");
                return true;
            }
            if (resetting) {
                sender.sendMessage("§cEin Reset läuft bereits.");
                return true;
            }
            sender.sendMessage("§eFarmwelt-Reset wird gestartet ...");
            startReset();
            return true;
        }

        if (!(sender instanceof Player player)) {
            sender.sendMessage("Nur Spieler können das Menü öffnen.");
            return true;
        }
        if (!player.hasPermission("farmwelt.use")) {
            player.sendMessage("§cDazu hast du keine Berechtigung.");
            return true;
        }
        openGui(player);
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command cmd, String alias, String[] args) {
        if (cmd.getName().equalsIgnoreCase("pvptoggle")) {
            List<String> o = new ArrayList<>();
            if (args.length == 1) for (String x : List.of("on", "off")) if (x.startsWith(args[0].toLowerCase())) o.add(x);
            return o;
        }
        if (!cmd.getName().equalsIgnoreCase("farmwelt")) return Collections.emptyList();
        if (args.length == 1 && sender.hasPermission("farmwelt.admin")
                && "reset".startsWith(args[0].toLowerCase())) {
            return List.of("reset");
        }
        return Collections.emptyList();
    }
}
