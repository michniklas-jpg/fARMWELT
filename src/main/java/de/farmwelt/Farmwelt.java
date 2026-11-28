package de.farmwelt;

import org.bukkit.Bukkit;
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
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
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

        stateFile = new File(getDataFolder(), "state.yml");
        if (stateFile.exists()) {
            lastReset = YamlConfiguration.loadConfiguration(stateFile).getLong("last-reset", 0L);
        }

        Bukkit.getPluginManager().registerEvents(this, this);
        Objects.requireNonNull(getCommand("farmwelt")).setExecutor(this);

        // Farmwelten nach dem Start laden bzw. erstellen
        Bukkit.getScheduler().runTask(this, () -> {
            World over = loadWorld(overName, World.Environment.NORMAL);
            World nether = loadWorld(netherName, World.Environment.NETHER);
            getLogger().info("Overworld '" + overName + "': " + (over != null ? "bereit" : "fehlt"));
            getLogger().info("Nether '" + netherName + "': " + (nether != null ? "bereit" : "fehlt"));
        });

        // Reset-Timer: prüft jede Sekunde
        computeNextReset();
        Bukkit.getScheduler().runTaskTimer(this, this::tick, 20L, 20L);
        if (resetEnabled) {
            getLogger().info("Farmwelt-Reset alle " + resetInterval + " Minuten aktiv.");
        }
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

    private World getMainWorld() {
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
    // Respawn und Join in der Farmwelt
    // ------------------------------------------------------------------

    /** Wer in einer Farmwelt stirbt (ohne Bett), startet am Spawn der Farmwelt. */
    @EventHandler
    public void onRespawn(PlayerRespawnEvent event) {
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
        Inventory inv = Bukkit.createInventory(holder, 27, title);
        holder.inv = inv;
        ItemStack filler = item(Material.GRAY_STAINED_GLASS_PANE, " ");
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
        if (args.length == 1 && sender.hasPermission("farmwelt.admin")
                && "reset".startsWith(args[0].toLowerCase())) {
            return List.of("reset");
        }
        return Collections.emptyList();
    }
}
