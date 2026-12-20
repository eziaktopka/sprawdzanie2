package pl.velormc.sprawdz;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.Sound;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

public class SprawdzPlugin extends JavaPlugin implements Listener, CommandExecutor, TabCompleter {

    private static final String PERM = "sprawdz.use";

    /** target UUID -> staff UUID */
    private final Map<UUID, UUID> checks = new ConcurrentHashMap<>();
    private final Map<UUID, Long> checkStart = new ConcurrentHashMap<>();
    private final Map<UUID, BanData> bans = new ConcurrentHashMap<>();

    private final Map<UUID, BanData> mutes = new ConcurrentHashMap<>();

    private final Map<UUID, List<Map<String, Object>>> history = new ConcurrentHashMap<>();
    private File historyFile;

    private File bansFile;
    private File mutesFile;
    private File locFile;
    private YamlConfiguration locYml;
    private SimpleDateFormat dateFormat;

    record BanData(String name, String admin, String reason, long date, long expires) {}

    static class SprawdzGui implements InventoryHolder {
        final UUID target;
        final String name;
        Inventory inventory;

        SprawdzGui(UUID target, String name) {
            this.target = target;
            this.name = name;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    // ------------------------------------------------------------------ lifecycle

    @Override
    public void onEnable() {
        saveDefaultConfig();
        getConfig().options().copyDefaults(true);
        saveConfig();
        dateFormat = new SimpleDateFormat("dd/MM/yyyy HH:mm");
        dateFormat.setTimeZone(TimeZone.getTimeZone("Europe/Warsaw"));

        locFile = new File(getDataFolder(), "lokalizacje.yml");
        locYml = YamlConfiguration.loadConfiguration(locFile);
        bansFile = new File(getDataFolder(), "bany.yml");
        mutesFile = new File(getDataFolder(), "mute.yml");
        historyFile = new File(getDataFolder(), "historia.yml");
        loadBans();
        loadHistory();

        Bukkit.getPluginManager().registerEvents(this, this);
        getCommand("sprawdz").setExecutor(this);
        getCommand("sprawdz").setTabCompleter(this);

        startGuiRefresh();

        // odswiezanie duzego napisu na ekranie sprawdzanych graczy
        Bukkit.getScheduler().runTaskTimer(this, () -> {
            for (UUID id : checks.keySet()) {
                Player p = Bukkit.getPlayer(id);
                if (p != null) showTitle(p);
            }
        }, 0L, 30L);
    }

    // ------------------------------------------------------------------ helpers

    private String color(String s) {
        return ChatColor.translateAlternateColorCodes('&', s == null ? "" : s);
    }

    private String msg(String path) {
        return color(getConfig().getString("wiadomosci.prefix", "")
                + getConfig().getString("wiadomosci." + path, path));
    }

    private String raw(String path) {
        return color(getConfig().getString("wiadomosci." + path, path));
    }

    private void showTitle(Player p) {
        p.sendTitle(color(getConfig().getString("sprawdzanie.tytul")),
                color(getConfig().getString("sprawdzanie.podtytul")), 0, 40, 0);
    }

    private Location getLoc(String key) {
        return locYml.getLocation(key);
    }

    private void setLoc(String key, Location l) {
        locYml.set(key, l);
        try {
            locYml.save(locFile);
        } catch (IOException e) {
            getLogger().warning("Nie udalo sie zapisac lokalizacji: " + e.getMessage());
        }
    }

    // ------------------------------------------------------------------ bans

    private void loadBans() {
        loadMap(bansFile, bans);
        loadMap(mutesFile, mutes);
    }

    private void loadMap(File file, Map<UUID, BanData> map) {
        map.clear();
        if (!file.exists()) return;
        YamlConfiguration y = YamlConfiguration.loadConfiguration(file);
        for (String key : y.getKeys(false)) {
            try {
                UUID id = UUID.fromString(key);
                map.put(id, new BanData(
                        y.getString(key + ".name", "?"),
                        y.getString(key + ".admin", "Console"),
                        y.getString(key + ".reason", "-"),
                        y.getLong(key + ".date"),
                        y.getLong(key + ".expires", -1)));
            } catch (IllegalArgumentException ignored) {
            }
        }
    }

    private void saveBans() {
        saveMap(bansFile, bans);
    }

    private void saveMutes() {
        saveMap(mutesFile, mutes);
    }

    private synchronized void saveMap(File file, Map<UUID, BanData> map) {
        YamlConfiguration y = new YamlConfiguration();
        for (Map.Entry<UUID, BanData> e : map.entrySet()) {
            String k = e.getKey().toString();
            BanData b = e.getValue();
            y.set(k + ".name", b.name());
            y.set(k + ".admin", b.admin());
            y.set(k + ".reason", b.reason());
            y.set(k + ".date", b.date());
            y.set(k + ".expires", b.expires());
        }
        try {
            getDataFolder().mkdirs();
            y.save(file);
        } catch (IOException ex) {
            getLogger().warning("Nie udalo sie zapisac banow: " + ex.getMessage());
        }
    }

    /** "7d", "12h", "1d12h30m", "perm" -> millis (-1 = perm) */
    private long parseTime(String s) {
        if (s == null) return -1;
        s = s.trim().toLowerCase();
        if (s.startsWith("perm")) return -1;
        Matcher m = Pattern.compile("(\\d+)([smhdw])").matcher(s);
        long total = 0;
        while (m.find()) {
            long n = Long.parseLong(m.group(1));
            total += switch (m.group(2)) {
                case "s" -> n * 1000L;
                case "m" -> n * 60_000L;
                case "h" -> n * 3_600_000L;
                case "d" -> n * 86_400_000L;
                default -> n * 604_800_000L;
            };
        }
        return total <= 0 ? -1 : total;
    }

    private String plural(long n, String one, String few, String many) {
        if (n == 1) return one;
        long m10 = n % 10, m100 = n % 100;
        if (m10 >= 2 && m10 <= 4 && !(m100 >= 12 && m100 <= 14)) return few;
        return many;
    }

    private String formatDuration(long ms) {
        if (ms < 0) return "Na zawsze";
        long minutes = ms / 60_000L;
        long d = minutes / 1440;
        long h = (minutes % 1440) / 60;
        long m = minutes % 60;
        List<String> parts = new ArrayList<>();
        if (d > 0) parts.add(d + " " + plural(d, "Dzień", "Dni", "Dni"));
        if (h > 0) parts.add(h + " " + plural(h, "Godzina", "Godziny", "Godzin"));
        if (m > 0) parts.add(m + " " + plural(m, "Minuta", "Minuty", "Minut"));
        if (parts.isEmpty()) return "Mniej niż minuta";
        return String.join(", ", parts);
    }

    private String banScreen(BanData b) {
        long remaining = b.expires() < 0 ? -1 : b.expires() - System.currentTimeMillis();
        String date;
        synchronized (dateFormat) {
            date = dateFormat.format(new Date(b.date()));
        }
        List<String> lines = getConfig().getStringList("ban-ekran");
        return lines.stream()
                .map(l -> color(l
                        .replace("{admin}", b.admin())
                        .replace("{data}", date)
                        .replace("{powod}", b.reason())
                        .replace("{czas}", formatDuration(remaining))))
                .collect(Collectors.joining("\n"));
    }

    private void applyBan(UUID id, String name, String admin, String key) {
        String reason = getConfig().getString("bany." + key + ".powod", key);
        String time = getConfig().getString("bany." + key + ".czas", "7d");
        applyBan(id, name, admin, reason, parseTime(time));
    }

    private void applyBan(UUID id, String name, String admin, String reason, long dur) {
        long now = System.currentTimeMillis();
        BanData data = new BanData(name, admin, reason, now, dur < 0 ? -1 : now + dur);
        bans.put(id, data);
        saveBans();
        addHistory(id, "ban", admin, reason, dur);
        checks.remove(id);

        Player online = Bukkit.getPlayer(id);
        if (online != null) {
            online.resetTitle();
            online.kickPlayer(banScreen(data));
        }
        announce("ogloszenie-ban", name, admin, reason, formatDuration(dur));
    }

    private void applyMute(UUID id, String name, String admin, String reason, long dur) {
        long now = System.currentTimeMillis();
        BanData data = new BanData(name, admin, reason, now, dur < 0 ? -1 : now + dur);
        mutes.put(id, data);
        saveMutes();
        addHistory(id, "mute", admin, reason, dur);

        Player online = Bukkit.getPlayer(id);
        if (online != null) online.sendMessage(muteMessage(data));
        announce("ogloszenie-mute", name, admin, reason, formatDuration(dur));
    }

    private void announce(String path, String nick, String admin, String reason, String time) {
        for (String l : getConfig().getStringList(path)) {
            Bukkit.broadcastMessage(color(l
                    .replace("{nick}", nick)
                    .replace("{admin}", admin)
                    .replace("{powod}", reason)
                    .replace("{czas}", time)));
        }
    }

    private String muteMessage(BanData m) {
        long remaining = m.expires() < 0 ? -1 : m.expires() - System.currentTimeMillis();
        return msg("mute-blokada")
                .replace("{powod}", m.reason())
                .replace("{czas}", formatDuration(remaining));
    }

    /** zwraca aktywnego mute'a gracza lub null (usuwa przeterminowane) */
    private BanData activeMute(UUID id) {
        BanData m = mutes.get(id);
        if (m == null) return null;
        if (m.expires() >= 0 && m.expires() <= System.currentTimeMillis()) {
            mutes.remove(id);
            saveMutes();
            return null;
        }
        return m;
    }

    private boolean validTime(String t) {
        if (!t.matches("(?i)perm(anent)?|(\\d+[smhdw])+")) return false;
        return t.toLowerCase().startsWith("perm") || parseTime(t) > 0;
    }

    private void punishCommand(CommandSender s, String[] a, boolean ban) {
        if (a.length < 4) {
            s.sendMessage(msg(ban ? "uzycie-tempban" : "uzycie-tempmute"));
            return;
        }
        String nick = a[1];
        if (!validTime(a[2])) {
            s.sendMessage(msg("zly-czas"));
            return;
        }
        long dur = parseTime(a[2]);
        String reason = String.join(" ", Arrays.copyOfRange(a, 3, a.length));

        UUID id;
        String name;
        Player online = Bukkit.getPlayerExact(nick);
        if (online != null) {
            id = online.getUniqueId();
            name = online.getName();
        } else {
            OfflinePlayer off = Bukkit.getOfflinePlayer(nick);
            if (!off.hasPlayedBefore()) {
                s.sendMessage(msg("gracz-nieznany"));
                return;
            }
            id = off.getUniqueId();
            name = off.getName() != null ? off.getName() : nick;
        }
        if (s instanceof Player self && self.getUniqueId().equals(id)) {
            s.sendMessage(msg("sam-siebie"));
            return;
        }
        String admin = (s instanceof Player adm) ? adm.getName() : "Console";
        if (ban) applyBan(id, name, admin, reason, dur);
        else applyMute(id, name, admin, reason, dur);
    }

    // ------------------------------------------------------------------ commands

    @Override
    public boolean onCommand(CommandSender s, Command c, String label, String[] a) {
        if (!s.hasPermission(PERM)) {
            s.sendMessage(msg("brak-uprawnien"));
            return true;
        }
        if (a.length == 0) {
            usage(s);
            return true;
        }

        switch (a[0].toLowerCase()) {
            case "ustaw" -> {
                if (!(s instanceof Player p)) {
                    s.sendMessage(msg("tylko-gracz"));
                    return true;
                }
                if (a.length < 2) {
                    usage(s);
                    return true;
                }
                if (a[1].equalsIgnoreCase("miejsce")) {
                    setLoc("miejsce", p.getLocation());
                    p.sendMessage(msg("ustawiono-miejsce"));
                } else if (a[1].equalsIgnoreCase("spawn")) {
                    setLoc("spawn", p.getLocation());
                    p.sendMessage(msg("ustawiono-spawn"));
                } else {
                    usage(s);
                }
            }
            case "gui" -> {
                if (!(s instanceof Player p)) {
                    s.sendMessage(msg("tylko-gracz"));
                    return true;
                }
                if (a.length < 2) {
                    usage(s);
                    return true;
                }
                openGui(p, a[1]);
            }
            case "unban" -> {
                if (a.length < 2) {
                    usage(s);
                    return true;
                }
                UUID found = null;
                String foundName = a[1];
                for (Map.Entry<UUID, BanData> e : bans.entrySet()) {
                    if (e.getValue().name().equalsIgnoreCase(a[1])) {
                        found = e.getKey();
                        foundName = e.getValue().name();
                        break;
                    }
                }
                if (found == null) {
                    s.sendMessage(msg("unban-brak"));
                } else {
                    bans.remove(found);
                    saveBans();
                    s.sendMessage(msg("unban-ok").replace("{nick}", foundName));
                }
            }
            case "tempban" -> punishCommand(s, a, true);
            case "tempmute" -> punishCommand(s, a, false);
            case "unmute" -> {
                if (a.length < 2) {
                    usage(s);
                    return true;
                }
                UUID found = null;
                String foundName = a[1];
                for (Map.Entry<UUID, BanData> e : mutes.entrySet()) {
                    if (e.getValue().name().equalsIgnoreCase(a[1])) {
                        found = e.getKey();
                        foundName = e.getValue().name();
                        break;
                    }
                }
                if (found == null) {
                    s.sendMessage(msg("unmute-brak"));
                } else {
                    mutes.remove(found);
                    saveMutes();
                    s.sendMessage(msg("unmute-ok").replace("{nick}", foundName));
                }
            }
            default -> startCheck(s, a[0]);
        }
        return true;
    }

    private void usage(CommandSender s) {
        for (String l : getConfig().getStringList("wiadomosci.uzycie")) s.sendMessage(color(l));
    }

    private void startCheck(CommandSender s, String nick) {
        if (!(s instanceof Player staff)) {
            s.sendMessage(msg("tylko-gracz"));
            return;
        }
        Player target = Bukkit.getPlayerExact(nick);
        if (target == null) {
            s.sendMessage(msg("gracz-offline"));
            return;
        }
        if (target.equals(staff)) {
            s.sendMessage(msg("sam-siebie"));
            return;
        }
        if (checks.containsKey(target.getUniqueId())) {
            s.sendMessage(msg("juz-sprawdzany"));
            return;
        }
        Location place = getLoc("miejsce");
        if (place == null) {
            s.sendMessage(msg("brak-miejsca"));
            return;
        }

        staff.teleport(place);
        target.teleport(place);
        checks.put(target.getUniqueId(), staff.getUniqueId());
        checkStart.put(target.getUniqueId(), System.currentTimeMillis());

        showTitle(target);
        target.sendMessage(msg("wezwanie"));
        staff.sendMessage(msg("rozpoczeto").replace("{nick}", target.getName()));
    }

    // ------------------------------------------------------------------ GUI

    static class ConfirmGui implements InventoryHolder {
        final UUID target;
        final String name;
        final String key;
        Inventory inventory;

        ConfirmGui(UUID target, String name, String key) {
            this.target = target;
            this.name = name;
            this.key = key;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    private ItemStack item(Material m, String name, List<String> lore) {
        ItemStack it = new ItemStack(m);
        ItemMeta meta = it.getItemMeta();
        meta.setDisplayName(color(name));
        if (lore != null && !lore.isEmpty()) meta.setLore(lore.stream().map(this::color).toList());
        meta.addItemFlags(ItemFlag.values());
        it.setItemMeta(meta);
        return it;
    }

    private Material mat(String name, Material def) {
        Material m = name == null ? null : Material.matchMaterial(name);
        return m == null ? def : m;
    }

    private String mmss(long ms) {
        long sec = Math.max(0, ms / 1000);
        return String.format("%02d:%02d", sec / 60, sec % 60);
    }

    private void click(Player p) {
        p.playSound(p.getLocation(), Sound.UI_BUTTON_CLICK, 0.7f, 1f);
    }

    private ItemStack headItem(SprawdzGui g) {
        Player online = Bukkit.getPlayer(g.target);
        OfflinePlayer off = online != null ? online : Bukkit.getOfflinePlayer(g.target);

        ItemStack head = new ItemStack(Material.PLAYER_HEAD);
        SkullMeta sm = (SkullMeta) head.getItemMeta();
        sm.setOwningPlayer(off);
        sm.setDisplayName(color("&c&l" + g.name));

        List<String> lore = new ArrayList<>();
        lore.add("&8&m                      ");
        lore.add(online != null ? "&7Status: &a&lONLINE" : "&7Status: &c&lOFFLINE");
        if (online != null) {
            lore.add("&7Świat: &f" + online.getWorld().getName());
        }
        UUID staffId = checks.get(g.target);
        if (staffId != null) {
            Player st = Bukkit.getPlayer(staffId);
            long started = checkStart.getOrDefault(g.target, System.currentTimeMillis());
            lore.add("&7Sprawdza: &f" + (st != null ? st.getName() : "?"));
            lore.add("&7Czas sprawdzania: &e&l" + mmss(System.currentTimeMillis() - started));
        } else {
            lore.add("&7Sprawdzanie: &8nie trwa");
        }
        lore.add("&8&m                      ");
        lore.add("&7Wylogowanie = ban &c&l"
                + formatDuration(parseTime(getConfig().getString("bany.wylogowanie.czas", "10d"))));
        sm.setLore(lore.stream().map(this::color).toList());
        head.setItemMeta(sm);
        return head;
    }

    private ItemStack pingItem(SprawdzGui g) {
        Player online = Bukkit.getPlayer(g.target);
        List<String> lore = new ArrayList<>();
        lore.add("&8&m                      ");
        if (online != null) {
            int ping = online.getPing();
            String col = ping < 60 ? "&a" : (ping < 120 ? "&e" : "&c");
            String opis = ping < 60 ? "Świetny" : (ping < 120 ? "Dobry" : "Wysoki");
            lore.add("&7Ping: " + col + "&l" + ping + " ms");
            lore.add("&7Połączenie: " + col + opis);
        } else {
            lore.add("&7Gracz jest &c&lOFFLINE");
        }
        return item(Material.CLOCK, "&b&lPING", lore);
    }

    private ItemStack historyItem(SprawdzGui g) {
        List<Map<String, Object>> list = history.getOrDefault(g.target, List.of());
        long bans = list.stream().filter(e -> "ban".equals(e.get("typ"))).count();
        long mutes = list.stream().filter(e -> "mute".equals(e.get("typ"))).count();

        List<String> lore = new ArrayList<>();
        lore.add("&8&m                      ");
        lore.add("&7Liczba banów: " + (bans > 0 ? "&c&l" : "&a&l") + bans);
        lore.add("&7Liczba mute: " + (mutes > 0 ? "&e&l" : "&a&l") + mutes);

        Map<String, Object> last = null;
        for (int i = list.size() - 1; i >= 0; i--) {
            if ("ban".equals(list.get(i).get("typ"))) {
                last = list.get(i);
                break;
            }
        }
        if (last != null) {
            Object d = last.get("data");
            long ts = d instanceof Number n ? n.longValue() : 0L;
            String date;
            synchronized (dateFormat) {
                date = dateFormat.format(new Date(ts));
            }
            lore.add("");
            lore.add("&7Ostatni ban:");
            lore.add("&f " + last.get("powod"));
            lore.add("&7 Czas: &c" + last.get("czas"));
            lore.add("&7 Przez: &f" + last.get("admin"));
            lore.add("&8 " + date);
        } else {
            lore.add("");
            lore.add("&aBrak banów w historii.");
        }
        return item(Material.BOOK, "&6&lHISTORIA GRACZA", lore);
    }

    private void loadHistory() {
        history.clear();
        if (!historyFile.exists()) return;
        YamlConfiguration y = YamlConfiguration.loadConfiguration(historyFile);
        for (String key : y.getKeys(false)) {
            try {
                UUID id = UUID.fromString(key);
                List<Map<String, Object>> list = new ArrayList<>();
                for (Map<?, ?> m : y.getMapList(key)) {
                    Map<String, Object> e = new HashMap<>();
                    for (Map.Entry<?, ?> en : m.entrySet()) e.put(String.valueOf(en.getKey()), en.getValue());
                    list.add(e);
                }
                history.put(id, list);
            } catch (IllegalArgumentException ignored) {
            }
        }
    }

    private synchronized void saveHistory() {
        YamlConfiguration y = new YamlConfiguration();
        for (Map.Entry<UUID, List<Map<String, Object>>> e : history.entrySet()) {
            y.set(e.getKey().toString(), e.getValue());
        }
        try {
            getDataFolder().mkdirs();
            y.save(historyFile);
        } catch (IOException ex) {
            getLogger().warning("Nie udalo sie zapisac historii: " + ex.getMessage());
        }
    }

    private void addHistory(UUID id, String type, String admin, String reason, long dur) {
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("typ", type);
        e.put("data", System.currentTimeMillis());
        e.put("admin", admin);
        e.put("powod", reason);
        e.put("czas", dur < 0 ? "Na zawsze" : formatDuration(dur));
        history.computeIfAbsent(id, k -> new ArrayList<>()).add(e);
        saveHistory();
    }

    private void startGuiRefresh() {
        Bukkit.getScheduler().runTaskTimer(this, () -> {
            for (Player p : Bukkit.getOnlinePlayers()) {
                InventoryHolder h = p.getOpenInventory().getTopInventory().getHolder();
                if (h instanceof SprawdzGui g && g.inventory != null) {
                    g.inventory.setItem(3, pingItem(g));
                    g.inventory.setItem(4, headItem(g));
                    g.inventory.setItem(5, historyItem(g));
                }
            }
        }, 20L, 20L);
    }

    private void openGui(Player staff, String nick) {
        UUID id;
        String name;
        Player online = Bukkit.getPlayerExact(nick);
        if (online != null) {
            id = online.getUniqueId();
            name = online.getName();
        } else {
            OfflinePlayer off = Bukkit.getOfflinePlayer(nick);
            if (!off.hasPlayedBefore()) {
                staff.sendMessage(msg("gracz-nieznany"));
                return;
            }
            id = off.getUniqueId();
            name = off.getName() != null ? off.getName() : nick;
        }

        SprawdzGui holder = new SprawdzGui(id, name);
        Inventory inv = Bukkit.createInventory(holder, 54,
                color(getConfig().getString("gui.tytul", "&8Sprawdzanie: &c{nick}").replace("{nick}", name)));
        holder.inventory = inv;

        Material edge = mat(getConfig().getString("gui.ramka"), Material.RED_STAINED_GLASS_PANE);
        Material bg = mat(getConfig().getString("gui.tlo"), Material.BLACK_STAINED_GLASS_PANE);
        Material sep = mat(getConfig().getString("gui.separator"), Material.ORANGE_STAINED_GLASS_PANE);

        for (int i = 0; i < 54; i++) {
            boolean border = i < 9 || i >= 45 || i % 9 == 0 || i % 9 == 8;
            boolean separator = i >= 28 && i <= 34;
            inv.setItem(i, item(border ? edge : (separator ? sep : bg), " ", null));
        }

        inv.setItem(3, pingItem(holder));
        inv.setItem(4, headItem(holder));
        inv.setItem(5, historyItem(holder));

        // powody banow (z configu)
        ConfigurationSection sec = getConfig().getConfigurationSection("gui.powody");
        if (sec != null) {
            for (String key : sec.getKeys(false)) {
                ConfigurationSection r = sec.getConfigurationSection(key);
                if (r == null) continue;
                int slot = r.getInt("slot", -1);
                if (slot < 0 || slot > 53) continue;
                List<String> lore = new ArrayList<>(r.getStringList("opis"));
                lore.add("");
                lore.add("&7Powód: &f" + getConfig().getString("bany." + key + ".powod", key));
                lore.add("&7Ban: &c&l" + formatDuration(parseTime(getConfig().getString("bany." + key + ".czas", "7d"))));
                lore.add("");
                lore.add("&e► Kliknij, aby zbanować");
                inv.setItem(slot, item(mat(r.getString("item"), Material.PAPER), r.getString("nazwa", key), lore));
            }
        }

        // przycisk CZYSTY
        ConfigurationSection cl = getConfig().getConfigurationSection("gui.przycisk-czysty");
        int cleanSlot = cl != null ? cl.getInt("slot", 40) : 40;
        List<String> cleanLore = cl != null ? cl.getStringList("opis") : List.of("&7Gracz jest czysty.");
        inv.setItem(cleanSlot, item(
                mat(cl != null ? cl.getString("item") : null, Material.EMERALD_BLOCK),
                cl != null ? cl.getString("nazwa", "&a&lCZYSTY") : "&a&lCZYSTY",
                cleanLore));

        // przycisk ZAMKNIJ
        ConfigurationSection zm = getConfig().getConfigurationSection("gui.przycisk-zamknij");
        int closeSlot = zm != null ? zm.getInt("slot", 49) : 49;
        inv.setItem(closeSlot, item(
                mat(zm != null ? zm.getString("item") : null, Material.ARROW),
                zm != null ? zm.getString("nazwa", "&c&lZAMKNIJ") : "&c&lZAMKNIJ",
                List.of("&7Zamyka menu bez żadnej kary.")));

        staff.openInventory(inv);
        staff.playSound(staff.getLocation(), Sound.BLOCK_ENDER_CHEST_OPEN, 0.8f, 1f);
    }

    private void openConfirm(Player staff, UUID id, String name, String key) {
        ConfirmGui c = new ConfirmGui(id, name, key);
        Inventory inv = Bukkit.createInventory(c, 27, color("&8Potwierdź ban: &c" + name));
        c.inventory = inv;

        Material bg = mat(getConfig().getString("gui.tlo"), Material.BLACK_STAINED_GLASS_PANE);
        Material edge = mat(getConfig().getString("gui.ramka"), Material.RED_STAINED_GLASS_PANE);
        for (int i = 0; i < 27; i++) {
            boolean border = i < 9 || i >= 18;
            inv.setItem(i, item(border ? edge : bg, " ", null));
        }

        String reason = getConfig().getString("bany." + key + ".powod", key);
        String time = formatDuration(parseTime(getConfig().getString("bany." + key + ".czas", "7d")));
        ConfigurationSection r = getConfig().getConfigurationSection("gui.powody." + key);

        inv.setItem(13, item(
                mat(r != null ? r.getString("item") : null, Material.PAPER),
                r != null ? r.getString("nazwa", key) : key,
                List.of("&7Gracz: &f" + name, "&7Powód: &f" + reason, "&7Ban: &c&l" + time)));
        inv.setItem(11, item(Material.LIME_CONCRETE, "&a&lPOTWIERDŹ BAN",
                List.of("&7Zbanować &f" + name + " &7na &c&l" + time + "&7?", "", "&a► Kliknij, aby zbanować")));
        inv.setItem(15, item(Material.RED_CONCRETE, "&c&lANULUJ",
                List.of("&7Wróć do menu sprawdzania.")));

        staff.openInventory(inv);
    }

    @EventHandler
    public void onClick(InventoryClickEvent e) {
        InventoryHolder holder = e.getInventory().getHolder();
        if (!(holder instanceof SprawdzGui) && !(holder instanceof ConfirmGui)) return;
        e.setCancelled(true);
        if (!(e.getWhoClicked() instanceof Player staff)) return;
        if (!staff.hasPermission(PERM)) return;
        if (e.getClickedInventory() == null || e.getClickedInventory() != e.getInventory()) return;

        final int slot = e.getSlot();
        final InventoryHolder h = holder;
        Bukkit.getScheduler().runTask(this, () -> {
            if (h instanceof SprawdzGui g) handleMain(staff, g, slot);
            else if (h instanceof ConfirmGui c) handleConfirm(staff, c, slot);
        });
    }

    @EventHandler
    public void onDrag(InventoryDragEvent e) {
        InventoryHolder h = e.getInventory().getHolder();
        if (h instanceof SprawdzGui || h instanceof ConfirmGui) e.setCancelled(true);
    }

    private void handleMain(Player staff, SprawdzGui g, int slot) {
        ConfigurationSection cl = getConfig().getConfigurationSection("gui.przycisk-czysty");
        ConfigurationSection zm = getConfig().getConfigurationSection("gui.przycisk-zamknij");
        int cleanSlot = cl != null ? cl.getInt("slot", 40) : 40;
        int closeSlot = zm != null ? zm.getInt("slot", 49) : 49;

        if (slot == cleanSlot) {
            clean(staff, g.target, g.name);
            return;
        }
        if (slot == closeSlot) {
            click(staff);
            staff.closeInventory();
            return;
        }
        ConfigurationSection sec = getConfig().getConfigurationSection("gui.powody");
        if (sec == null) return;
        for (String key : sec.getKeys(false)) {
            if (sec.getInt(key + ".slot", -1) == slot) {
                click(staff);
                if (getConfig().getBoolean("gui.potwierdzenie", true)) {
                    openConfirm(staff, g.target, g.name, key);
                } else {
                    punish(staff, g.target, g.name, key);
                }
                return;
            }
        }
    }

    private void handleConfirm(Player staff, ConfirmGui c, int slot) {
        if (slot == 11) {
            punish(staff, c.target, c.name, c.key);
        } else if (slot == 15) {
            click(staff);
            openGui(staff, c.name);
        }
    }

    private void clean(Player staff, UUID id, String name) {
        staff.closeInventory();
        Player target = Bukkit.getPlayer(id);
        if (target == null) {
            staff.sendMessage(msg("gracz-offline"));
            return;
        }
        Location spawn = getLoc("spawn");
        if (spawn == null) {
            staff.sendMessage(msg("brak-spawnu"));
            return;
        }
        checks.remove(id);
        target.resetTitle();
        target.teleport(spawn);
        target.sendMessage(msg("czysty-gracz"));
        staff.sendMessage(msg("czysty-admin").replace("{nick}", name));
        staff.playSound(staff.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.8f, 1f);
    }

    private void punish(Player staff, UUID id, String name, String key) {
        staff.closeInventory();
        staff.playSound(staff.getLocation(), Sound.BLOCK_ANVIL_USE, 0.8f, 1f);
        applyBan(id, name, staff.getName(), key);
    }

    // ------------------------------------------------------------------ listeners

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPreLogin(AsyncPlayerPreLoginEvent e) {
        BanData b = bans.get(e.getUniqueId());
        if (b == null) return;
        if (b.expires() >= 0 && b.expires() <= System.currentTimeMillis()) {
            bans.remove(e.getUniqueId());
            saveBans();
            return;
        }
        e.disallow(AsyncPlayerPreLoginEvent.Result.KICK_BANNED, banScreen(b));
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        Player p = e.getPlayer();
        UUID staffId = checks.remove(p.getUniqueId());
        if (staffId != null) {
            Player staff = Bukkit.getPlayer(staffId);
            String adminName = staff != null ? staff.getName() : "Console";
            applyBan(p.getUniqueId(), p.getName(), adminName, "wylogowanie");
            Bukkit.broadcast(msg("wylogowal").replace("{nick}", p.getName()), PERM);
            return;
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onChat(AsyncPlayerChatEvent e) {
        BanData m = activeMute(e.getPlayer().getUniqueId());
        if (m == null) return;
        e.setCancelled(true);
        e.getPlayer().sendMessage(muteMessage(m));
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onMutedCommand(PlayerCommandPreprocessEvent e) {
        BanData m = activeMute(e.getPlayer().getUniqueId());
        if (m == null) return;
        String cmd = e.getMessage().substring(1).split(" ")[0].toLowerCase();
        if (cmd.contains(":")) cmd = cmd.substring(cmd.indexOf(':') + 1);
        if (getConfig().getStringList("mute-zablokowane-komendy").contains(cmd)) {
            e.setCancelled(true);
            e.getPlayer().sendMessage(muteMessage(m));
        }
    }

    @EventHandler
    public void onMove(PlayerMoveEvent e) {
        if (!getConfig().getBoolean("sprawdzanie.zamroz", true)) return;
        if (!checks.containsKey(e.getPlayer().getUniqueId())) return;
        Location f = e.getFrom(), t = e.getTo();
        if (t == null) return;
        if (f.getX() != t.getX() || f.getY() != t.getY() || f.getZ() != t.getZ()) {
            Location back = f.clone();
            back.setYaw(t.getYaw());
            back.setPitch(t.getPitch());
            e.setTo(back);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onCommandUse(PlayerCommandPreprocessEvent e) {
        if (!getConfig().getBoolean("sprawdzanie.blokuj-komendy", true)) return;
        if (checks.containsKey(e.getPlayer().getUniqueId())) {
            e.setCancelled(true);
            e.getPlayer().sendMessage(color("&cNie możesz używać komend podczas sprawdzania!"));
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onDamage(EntityDamageEvent e) {
        if (!getConfig().getBoolean("sprawdzanie.niesmiertelny", true)) return;
        if (e.getEntity() instanceof Player p && checks.containsKey(p.getUniqueId())) {
            e.setCancelled(true);
        }
    }

    // ------------------------------------------------------------------ tab complete

    @Override
    public List<String> onTabComplete(CommandSender s, Command c, String alias, String[] a) {
        if (!s.hasPermission(PERM)) return List.of();
        List<String> out = new ArrayList<>();
        if (a.length == 1) {
            out.addAll(List.of("gui", "ustaw", "unban", "tempban", "tempmute", "unmute"));
            Bukkit.getOnlinePlayers().forEach(p -> out.add(p.getName()));
        } else if (a.length == 2) {
            switch (a[0].toLowerCase()) {
                case "ustaw" -> out.addAll(List.of("miejsce", "spawn"));
                case "gui" -> Bukkit.getOnlinePlayers().forEach(p -> out.add(p.getName()));
                case "unban" -> bans.values().forEach(b -> out.add(b.name()));
                case "unmute" -> mutes.values().forEach(b -> out.add(b.name()));
                case "tempban", "tempmute" -> Bukkit.getOnlinePlayers().forEach(p -> out.add(p.getName()));
                default -> {
                }
            }
        }
        if (a.length == 3 && (a[0].equalsIgnoreCase("tempban") || a[0].equalsIgnoreCase("tempmute"))) {
            out.addAll(List.of("1h", "1d", "3d", "7d", "30d", "perm"));
        }
        String last = a[a.length - 1].toLowerCase();
        return out.stream().filter(x -> x.toLowerCase().startsWith(last)).sorted().toList();
    }
}
