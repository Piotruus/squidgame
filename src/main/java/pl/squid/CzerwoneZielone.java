package pl.squid;

import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.meta.BookMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.entity.*;
import org.bukkit.event.player.*;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.scoreboard.Team;
import org.bukkit.util.Transformation;
import org.bukkit.util.Vector;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;

public class CzerwoneZielone extends JavaPlugin implements Listener {
    private enum Stan { LOBBY, ODLICZANIE, ZIELONE, OBROT, CZERWONE }

    private Stan stan = Stan.LOBBY;
    private final Set<UUID> gracze = new LinkedHashSet<>();
    private final Set<UUID> naMecie = new LinkedHashSet<>();
    private final Map<UUID, Location> kotwice = new HashMap<>();
    private final Map<UUID, GameMode> tryby = new HashMap<>();
    private ItemDisplay lalka;
    private BukkitTask petla;
    private int tickiFazy, dlugoscFazy, tickiRundy, tickiOdliczania;
    private final Set<UUID> uczestnicy = new LinkedHashSet<>();
    private final List<UUID> podium = new ArrayList<>();

    @Override
    public void onEnable() {
        saveDefaultConfig();
        getServer().getPluginManager().registerEvents(this, this);
        petla = getServer().getScheduler().runTaskTimer(this, this::tick, 1L, 1L);
        getServer().getOnlinePlayers().forEach(this::synchronizuj);
        getServer().getScheduler().runTaskTimer(this, this::harmonogram, 20L, 20L);
    }

    @Override
    public void onDisable() {
        for (UUID id : new ArrayList<>(gracze)) usun(id, true);
        if (petla != null) petla.cancel();
        usunLalke();
    }

    // ---------- komendy ----------
    @Override
    public boolean onCommand(CommandSender s, Command c, String label, String[] a) {
        if (!(s instanceof Player p) || a.length == 0) return false;
        String k = a[0].toLowerCase(Locale.ROOT);
        if (k.equals("join")) { dolacz(p); return true; }
        if (k.equals("leave")) {
            if (gracze.contains(p.getUniqueId())) { usun(p.getUniqueId(), true); msg(p, "Opuszczasz gre."); }
            return true;
        }
        if (!p.hasPermission("squidgame.admin")) { msg(p, "Brak uprawnien."); return true; }
        switch (k) {
            case "setstart", "setmeta", "setlalka", "setspawn" -> {
                if (stan != Stan.LOBBY) { msg(p, "Najpierw zatrzymaj gre."); return true; }
                String klucz = k.substring(3);
                getConfig().set("punkty." + klucz, p.getLocation());
                saveConfig();
                if (klucz.equals("lalka")) postawLalke();
                msg(p, "Zapisano punkt: " + klucz);
            }
            case "start" -> odliczaj(p);
            case "stop" -> { koniec(false); msg(p, "Zatrzymano."); }
            case "reload" -> { reloadConfig(); msg(p, "Przeladowano."); }
            default -> { return false; }
        }
        return true;
    }

    private Location punkt(String n) { return getConfig().getLocation("punkty." + n); }

    private Location spawn() {
        Location l = punkt("spawn");
        return l != null ? l : getServer().getWorlds().get(0).getSpawnLocation();
    }

    private void msg(Player p, String t) { p.sendMessage(ChatColor.RED + "[SquidGame] " + ChatColor.WHITE + t); }

    private void dolacz(Player p) {
        if (stan != Stan.LOBBY && stan != Stan.ODLICZANIE) { msg(p, "Runda juz trwa."); return; }
        if (punkt("start") == null || punkt("meta") == null || punkt("lalka") == null) { msg(p, "Arena nie jest ustawiona."); return; }
        if (gracze.size() >= getConfig().getInt("max-graczy")) { msg(p, "Brak miejsc."); return; }
        if (p.isInsideVehicle() || p.isDead() || !gracze.add(p.getUniqueId())) return;
        tryby.put(p.getUniqueId(), p.getGameMode());
        p.setGameMode(GameMode.ADVENTURE);
        p.setFlying(false);
        p.setAllowFlight(false);
        p.setGliding(false);
        for (PotionEffect e : p.getActivePotionEffects()) p.removePotionEffect(e.getType());
        Location l = punkt("start").clone();
        Vector bok = kierunek().crossProduct(new Vector(0, 1, 0));
        double pol = getConfig().getDouble("polowa-szerokosci") - 2;
        l.add(bok.multiply(ThreadLocalRandom.current().nextDouble(-pol, pol)));
        l.setDirection(kierunek());
        p.teleport(l);
        druzyna().addEntry(p.getName());
        msg(p, "Dolaczyles (" + gracze.size() + ").");
        if (stan == Stan.LOBBY && getConfig().getBoolean("auto-start-po-dolaczeniu", false)
                && gracze.size() >= getConfig().getInt("min-graczy")) odliczaj(p);
    }

    private Team druzyna() {
        var board = getServer().getScoreboardManager().getMainScoreboard();
        Team t = board.getTeam("sg_gracze");
        if (t == null) t = board.registerNewTeam("sg_gracze");
        t.setOption(Team.Option.COLLISION_RULE, Team.OptionStatus.NEVER);
        return t;
    }

    private void odliczaj(Player kto) {
        if (stan != Stan.LOBBY || gracze.isEmpty()) { msg(kto, "Nie mozna teraz wystartowac."); return; }
        stan = Stan.ODLICZANIE;
        tickiOdliczania = getConfig().getInt("odliczanie-sekund") * 20;
        postawLalke();
    }

    // ---------- starty o godzinach ----------
    private String ostatniaMinuta = "";

    private void harmonogram() {
        List<String> godziny = getConfig().contains("godziny-startu", true)
                ? getConfig().getStringList("godziny-startu") : List.of("10:00", "15:00", "21:00");
        var teraz = java.time.ZonedDateTime.now(java.time.ZoneId.of("Europe/Warsaw"));
        var format = java.time.format.DateTimeFormatter.ofPattern("HH:mm");
        String minuta = teraz.format(format);
        if (minuta.equals(ostatniaMinuta)) return;
        ostatniaMinuta = minuta;
        if (godziny.contains(teraz.plusMinutes(5).format(format))) oglos("Czerwone, Zielone za 5 minut! Wejdz i kliknij Dolacz.");
        if (godziny.contains(teraz.plusMinutes(1).format(format))) oglos("Czerwone, Zielone za minute!");
        if (!godziny.contains(minuta) || stan != Stan.LOBBY) return;
        if (gracze.size() < getConfig().getInt("min-graczy")) {
            oglos("Za malo graczy, runda odwolana.");
            return;
        }
        stan = Stan.ODLICZANIE;
        tickiOdliczania = getConfig().getInt("odliczanie-sekund") * 20;
        postawLalke();
        oglos("Startujemy!");
    }

    private void oglos(String t) {
        getServer().broadcastMessage(ChatColor.RED + "[SquidGame] " + ChatColor.WHITE + t);
    }

    // ---------- petla gry ----------
    private void tick() {
        if (stan == Stan.LOBBY) return;
        if (stan == Stan.ODLICZANIE) {
            if (gracze.isEmpty()) { koniec(false); return; }
            if (tickiOdliczania % 20 == 0) tytul(ChatColor.YELLOW + "" + (tickiOdliczania / 20), "Przygotuj sie");
            if (tickiOdliczania-- <= 0) {
                uczestnicy.clear();
                uczestnicy.addAll(gracze);
                podium.clear();
                tickiRundy = getConfig().getInt("czas-rundy-sekund") * 20;
                zielone();
            }
            return;
        }
        tickiRundy--;
        tickiFazy++;
        int obrot = Math.max(1, getConfig().getInt("obrot-tickow"));
        if (stan == Stan.ZIELONE && tickiFazy >= dlugoscFazy) {
            stan = Stan.OBROT;
            tickiFazy = 0;
            tytul(ChatColor.YELLOW + "UWAGA!", "");
        } else if (stan == Stan.OBROT) {
            obrocLalke(180f - 180f * Math.min(1f, (float) tickiFazy / obrot));
            if (tickiFazy % 4 == 0) dzwiek(Sound.BLOCK_NOTE_BLOCK_HAT, 1.5f);
            if (tickiFazy >= obrot) {
                stan = Stan.CZERWONE;
                tickiFazy = 0;
                dlugoscFazy = losuj("czerwone-sekund");
                kotwice.clear();
                tytul(ChatColor.RED + "CZERWONE", "Stoj!");
                dzwiek(Sound.BLOCK_NOTE_BLOCK_BASS, 0.5f);
            }
        } else if (stan == Stan.CZERWONE) {
            if (tickiFazy > getConfig().getInt("tolerancja-tickow")) sprawdzRuch();
            if (tickiFazy >= dlugoscFazy + getConfig().getInt("tolerancja-tickow")) zielone();
        }
        sprawdzPozycje();
        for (Player p : online()) {
            p.sendActionBar(net.kyori.adventure.text.Component.text("Czas: " + Math.max(0, tickiRundy / 20) + " s"));
        }
        if (stan != Stan.LOBBY && (tickiRundy <= 0 || naMecie.containsAll(gracze))) koniec(true);
    }

    private void zielone() {
        stan = Stan.ZIELONE;
        tickiFazy = 0;
        dlugoscFazy = losuj("zielone-sekund");
        kotwice.clear();
        obrocLalke(180f);
        tytul(ChatColor.GREEN + "ZIELONE", "Biegnij!");
        dzwiek(Sound.BLOCK_NOTE_BLOCK_PLING, 1.2f);
    }

    private int losuj(String klucz) {
        List<Integer> z = getConfig().getIntegerList(klucz);
        return ThreadLocalRandom.current().nextInt(z.get(0) * 20, z.get(1) * 20 + 1);
    }

    private void sprawdzRuch() {
        for (Player p : online()) {
            UUID id = p.getUniqueId();
            if (naMecie.contains(id)) continue;
            Location teraz = p.getLocation();
            Location kotwica = kotwice.get(id);
            if (kotwica == null || !widzi(p)) { kotwice.put(id, teraz); continue; }
            if (kotwica.getWorld() != teraz.getWorld() || kotwica.distance(teraz) > getConfig().getDouble("prog-ruchu")) {
                eliminuj(p, "Ruszyles sie!");
            }
        }
    }

    private boolean widzi(Player p) {
        Location oko = punkt("lalka").clone().add(0, getConfig().getDouble("wysokosc-oczu-lalki"), 0);
        if (oko.getWorld() != p.getWorld()) return false;
        Vector bok = kierunek().crossProduct(new Vector(0, 1, 0)).multiply(0.28);
        double h = p.getHeight();
        for (double y : new double[]{0.15, h * 0.5, h - 0.1}) {
            for (int i = -1; i <= 1; i++) {
                Location cel = p.getLocation().add(bok.clone().multiply(i)).add(0, y, 0);
                Vector d = cel.toVector().subtract(oko.toVector());
                double dl = d.length();
                if (dl < 0.5) return true;
                if (oko.getWorld().rayTraceBlocks(oko, d.normalize(), dl, FluidCollisionMode.NEVER, true) == null) return true;
            }
        }
        return false;
    }

    private Vector kierunek() {
        Vector v = punkt("meta").toVector().subtract(punkt("start").toVector());
        return v.setY(0).normalize();
    }

    private void sprawdzPozycje() {
        Location start = punkt("start");
        Vector dir = kierunek();
        double dl = punkt("meta").toVector().subtract(start.toVector()).setY(0).length();
        for (Player p : online()) {
            if (naMecie.contains(p.getUniqueId())) continue;
            if (p.getWorld() != start.getWorld()) { eliminuj(p, "Opusciles arene."); continue; }
            Vector w = p.getLocation().toVector().subtract(start.toVector()).setY(0);
            double przod = w.dot(dir);
            double bok = w.clone().subtract(dir.clone().multiply(przod)).length();
            if (bok > getConfig().getDouble("polowa-szerokosci") || przod < -12) { eliminuj(p, "Opusciles arene."); continue; }
            if (przod >= dl) {
                naMecie.add(p.getUniqueId());
                msg(p, "Dotarles do mety! Miejsce: " + naMecie.size());
                p.playSound(p.getLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, 1f, 1f);
                if (podium.size() < 3 && !podium.contains(p.getUniqueId())) {
                    podium.add(p.getUniqueId());
                    oglos(MEDALE[podium.size() - 1] + " " + ChatColor.BOLD + p.getName() + ChatColor.WHITE + " na mecie!");
                    fajerwerk(p.getLocation());
                    kolejkuj(p.getUniqueId(), "miejsce" + podium.size());
                }
            }
        }
    }

    private void eliminuj(Player p, String powod) {
        p.getWorld().spawnParticle(Particle.FLAME, p.getLocation().add(0, 1, 0), 30, 0.3, 0.5, 0.3, 0.05);
        p.playSound(p.getLocation(), Sound.ENTITY_FIREWORK_ROCKET_BLAST, 1f, 0.6f);
        msg(p, "Odpadasz! " + powod);
        usun(p.getUniqueId(), true);
    }

    private void usun(UUID id, boolean naSpawn) {
        gracze.remove(id);
        naMecie.remove(id);
        kotwice.remove(id);
        GameMode tryb = tryby.remove(id);
        Player p = getServer().getPlayer(id);
        if (p == null) return;
        druzyna().removeEntry(p.getName());
        if (tryb != null) p.setGameMode(tryb);
        if (naSpawn) p.teleport(spawn());
        // przy wylaczaniu pluginu eventy nie dzialaja, wiec sprawdzamy tez recznie
        if (naSpawn) synchronizuj(p);
    }

    private void koniec(boolean wyniki) {
        if (wyniki) {
            for (Player p : online()) if (!naMecie.contains(p.getUniqueId())) eliminuj(p, "Koniec czasu.");
            ogloszenieWynikow();
            for (UUID id : uczestnicy) kolejkuj(id, "kazdy");
        }
        uczestnicy.clear();
        stan = Stan.LOBBY;
        for (UUID id : new ArrayList<>(gracze)) usun(id, true);
        naMecie.clear();
        obrocLalke(0f);
    }

    // ---------- nagrody ----------
    private static final String[] MEDALE = {
            ChatColor.GOLD + "\u2605 1. MIEJSCE",
            ChatColor.GRAY + "\u2605 2. MIEJSCE",
            ChatColor.DARK_RED + "\u2605 3. MIEJSCE"};

    private List<String> komendyNagrody(String typ) {
        String klucz = "skrzynie." + typ;
        if (getConfig().contains(klucz, true)) return getConfig().getStringList(klucz);
        List<String> skrzynie = switch (typ) {
            case "miejsce1" -> List.of("skarbow 1", "epicka 2", "eventow 2");
            case "miejsce2" -> List.of("epicka 1", "eventow 1", "rzadka 2");
            case "miejsce3" -> List.of("rzadka 2", "eventow 1");
            default -> List.of("anarchiczna 2");
        };
        return skrzynie.stream().map(x -> "getcase give %player% " + x).toList();
    }

    private File plikNagrod() { return new File(getDataFolder(), "nagrody.yml"); }

    /** Nagroda czeka na dysku, az gracz bedzie poza swiatem minigry. */
    private void kolejkuj(UUID id, String typ) {
        String nick = getServer().getOfflinePlayer(id).getName();
        if (nick == null) return;
        YamlConfiguration y = YamlConfiguration.loadConfiguration(plikNagrod());
        List<String> lista = new ArrayList<>(y.getStringList(id.toString()));
        for (String cmd : komendyNagrody(typ)) lista.add(cmd.replace("%player%", nick));
        y.set(id.toString(), lista);
        try { y.save(plikNagrod()); }
        catch (IOException ex) { getLogger().severe("Nagrody " + nick + " " + typ + ": " + ex.getMessage()); }
        Player p = getServer().getPlayer(id);
        if (p != null) wydajPozniej(p);
    }

    private void wydajPozniej(Player p) {
        if (isEnabled()) getServer().getScheduler().runTaskLater(this, () -> wydaj(p), 40L);
    }

    private void wydaj(Player p) {
        if (!p.isOnline() || wSwiecie(p) || plik(p).exists()) return;
        YamlConfiguration y = YamlConfiguration.loadConfiguration(plikNagrod());
        List<String> lista = y.getStringList(p.getUniqueId().toString());
        if (lista.isEmpty()) return;
        y.set(p.getUniqueId().toString(), null);
        try { y.save(plikNagrod()); }
        catch (IOException ex) { getLogger().severe("Nagrody: " + ex.getMessage()); return; }
        for (String cmd : lista) getServer().dispatchCommand(getServer().getConsoleSender(), cmd);
        p.sendTitle(ChatColor.GOLD + "NAGRODY!", ChatColor.YELLOW + "Twoje skrzynie juz sa", 10, 60, 20);
        p.playSound(p.getLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, 1f, 1f);
    }

    private void ogloszenieWynikow() {
        String linia = ChatColor.RED + "" + ChatColor.STRIKETHROUGH + "                                        ";
        getServer().broadcastMessage(linia);
        getServer().broadcastMessage(ChatColor.GREEN + "" + ChatColor.BOLD + "  CZERWONE, ZIELONE - WYNIKI");
        if (podium.isEmpty()) getServer().broadcastMessage(ChatColor.GRAY + "  Nikt nie dobiegl do mety!");
        for (int i = 0; i < podium.size(); i++) {
            getServer().broadcastMessage("  " + MEDALE[i] + ChatColor.WHITE + "  " + getServer().getOfflinePlayer(podium.get(i)).getName());
        }
        getServer().broadcastMessage(ChatColor.LIGHT_PURPLE + "  Kazdy uczestnik: 2x skrzynia anarchiczna");
        getServer().broadcastMessage(linia);
    }

    private void fajerwerk(Location l) {
        java.util.function.Consumer<Firework> ustaw = f -> {
            var m = f.getFireworkMeta();
            m.addEffect(FireworkEffect.builder().with(FireworkEffect.Type.STAR)
                    .withColor(Color.YELLOW, Color.LIME).withFade(Color.RED).trail(true).build());
            m.setPower(1);
            f.setFireworkMeta(m);
        };
        l.getWorld().spawn(l.clone().add(0, 1, 0), Firework.class, ustaw);
    }

    private List<Player> online() {
        List<Player> l = new ArrayList<>();
        for (UUID id : gracze) { Player p = getServer().getPlayer(id); if (p != null) l.add(p); }
        return l;
    }

    private void tytul(String a, String b) { for (Player p : online()) p.sendTitle(a, b, 0, 25, 5); }

    private void dzwiek(Sound s, float ton) { for (Player p : online()) p.playSound(p.getLocation(), s, 1f, ton); }

    // ---------- lalka ----------
    private void postawLalke() {
        usunLalke();
        Location l = punkt("lalka");
        if (l == null) return;
        float skala = (float) getConfig().getDouble("skala-lalki");
        Location poz = l.clone();
        poz.setPitch(0);
        l.getChunk().addPluginChunkTicket(this);
        java.util.function.Consumer<ItemDisplay> ustaw = d -> {
            ItemStack it = new ItemStack(Material.PAPER);
            ItemMeta m = it.getItemMeta();
            m.setCustomModelData(getConfig().getInt("custom-model-data"));
            it.setItemMeta(m);
            d.setItemStack(it);
            d.setPersistent(false);
            d.setViewRange(4f);
            // model ma srodek w polowie bloku, wiec podnosimy o polowe skali
            d.setTransformation(new Transformation(new Vector3f(0, skala / 2f, 0), new Quaternionf(),
                    new Vector3f(skala, skala, skala), new Quaternionf()));
        };
        lalka = l.getWorld().spawn(poz, ItemDisplay.class, ustaw);
        obrocLalke(0f);
    }

    /** 0 = patrzy na graczy, 180 = tylem */
    private void obrocLalke(float kat) {
        if (lalka == null || !lalka.isValid() || punkt("start") == null || punkt("lalka") == null) return;
        Vector d = punkt("start").toVector().subtract(punkt("lalka").toVector());
        float yaw = (float) Math.toDegrees(Math.atan2(-d.getX(), d.getZ()));
        lalka.setRotation(yaw + kat + (float) getConfig().getDouble("korekta-obrotu"), 0);
    }

    private void usunLalke() {
        if (lalka != null) lalka.remove();
        lalka = null;
        Location l = punkt("lalka");
        if (l != null && l.getWorld() != null) l.getChunk().removePluginChunkTicket(this);
    }

    // ---------- osobny ekwipunek w swiecie minigry ----------
    private boolean wSwiecie(Player p) {
        return p.getWorld().getName().equalsIgnoreCase(getConfig().getString("swiat", "squidgame"));
    }

    private File plik(Player p) { return new File(getDataFolder(), "ekwipunki/" + p.getUniqueId() + ".yml"); }

    /** Plik istnieje = normalne itemy gracza sa schowane. Nigdy go nie nadpisujemy. */
    private void synchronizuj(Player p) {
        File f = plik(p);
        if (wSwiecie(p)) {
            if (!f.exists()) {
                p.closeInventory();
                if (!zapisz(p, f)) {
                    msg(p, "Nie udalo sie zapisac ekwipunku, zglos to adminowi.");
                    return;
                }
                p.getInventory().clear();
                p.setLevel(0);
                p.setExp(0f);
                dajItemy(p);
                p.saveData();
            } else {
                dajItemy(p);
            }
        } else {
            if (f.exists()) przywroc(p, f);
            wydajPozniej(p);
        }
    }

    private boolean zapisz(Player p, File f) {
        YamlConfiguration y = new YamlConfiguration();
        y.set("itemy", Arrays.asList(p.getInventory().getContents()));
        y.set("level", p.getLevel());
        y.set("exp", (double) p.getExp());
        try {
            File tmp = new File(f.getPath() + ".tmp");
            y.save(tmp);
            Files.move(tmp.toPath(), f.toPath(), StandardCopyOption.REPLACE_EXISTING);
            return true;
        } catch (IOException ex) {
            getLogger().severe("Zapis ekwipunku " + p.getName() + ": " + ex.getMessage());
            return false;
        }
    }

    private void przywroc(Player p, File f) {
        YamlConfiguration y = new YamlConfiguration();
        try {
            y.load(f);
        } catch (Exception ex) {
            getLogger().severe("Odczyt ekwipunku " + p.getName() + ": " + ex.getMessage());
            return;
        }
        List<?> lista = y.getList("itemy");
        if (lista == null) return;
        p.closeInventory();
        p.getInventory().clear();
        p.getInventory().setContents(lista.toArray(new ItemStack[0]));
        p.setLevel(y.getInt("level"));
        p.setExp((float) y.getDouble("exp"));
        p.saveData();
        if (!f.delete()) getLogger().severe("Nie mozna usunac " + f.getPath());
    }

    private NamespacedKey klucz() { return new NamespacedKey(this, "item"); }

    private ItemStack item(Material mat, String nazwa, String typ) {
        ItemStack it = new ItemStack(mat);
        ItemMeta m = it.getItemMeta();
        m.setDisplayName(nazwa);
        m.getPersistentDataContainer().set(klucz(), PersistentDataType.STRING, typ);
        it.setItemMeta(m);
        return it;
    }

    private void dajItemy(Player p) {
        ItemStack ksiazka = item(Material.WRITTEN_BOOK, ChatColor.YELLOW + "Zasady gry", "zasady");
        BookMeta b = (BookMeta) ksiazka.getItemMeta();
        b.setTitle("Zasady");
        b.setAuthor("SquidGame");
        b.addPage("CZERWONE, ZIELONE\n\nZielone: biegnij.\nCzerwone: stoj.\n\nRuszysz sie przy lalce = odpadasz.",
                "Chowaj sie za sianem.\n\nDobiegnij do mety przed koncem czasu.");
        ksiazka.setItemMeta(b);
        p.getInventory().setItem(0, item(Material.LIME_DYE, ChatColor.GREEN + "Dolacz do gry", "join"));
        p.getInventory().setItem(4, ksiazka);
        p.getInventory().setItem(8, item(Material.RED_DYE, ChatColor.RED + "Wyjdz", "leave"));
    }

    @EventHandler public void wejscie(PlayerJoinEvent e) { synchronizuj(e.getPlayer()); }
    @EventHandler public void zmianaSwiata(PlayerChangedWorldEvent e) {
        Player p = e.getPlayer();
        if (!wSwiecie(p) && gra(p)) usun(p.getUniqueId(), false);
        synchronizuj(p);
    }
    @EventHandler public void odrodzenie(PlayerRespawnEvent e) {
        getServer().getScheduler().runTask(this, () -> synchronizuj(e.getPlayer()));
    }
    @EventHandler public void klik(PlayerInteractEvent e) {
        Player p = e.getPlayer();
        if (!wSwiecie(p) || e.getHand() != EquipmentSlot.HAND || e.getItem() == null || !e.getItem().hasItemMeta()) return;
        if (e.getAction() != Action.RIGHT_CLICK_AIR && e.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        String typ = e.getItem().getItemMeta().getPersistentDataContainer().get(klucz(), PersistentDataType.STRING);
        if (typ == null || typ.equals("zasady")) return;
        e.setCancelled(true);
        // tick pozniej, bo teleport w trakcie klikniecia bywa zawodny
        getServer().getScheduler().runTask(this, () -> {
            if (typ.equals("join")) {
                if (!gra(p)) dolacz(p);
            } else if (gra(p)) {
                usun(p.getUniqueId(), true);
            } else {
                p.teleport(spawn());
            }
        });
    }

    private boolean zablokowany(Entity e) {
        return e instanceof Player p && wSwiecie(p) && p.getGameMode() != GameMode.CREATIVE;
    }

    @EventHandler public void smiercWSwiecie(PlayerDeathEvent e) {
        if (!wSwiecie(e.getEntity())) return;
        e.setKeepInventory(true);
        e.setKeepLevel(true);
        e.getDrops().clear();
        e.setDroppedExp(0);
    }
    @EventHandler public void klikEq(InventoryClickEvent e) { if (zablokowany(e.getWhoClicked())) e.setCancelled(true); }
    @EventHandler public void zamiana(PlayerSwapHandItemsEvent e) { if (zablokowany(e.getPlayer())) e.setCancelled(true); }
    @EventHandler public void rzut(PlayerDropItemEvent e) { if (zablokowany(e.getPlayer())) e.setCancelled(true); }
    @EventHandler public void podnies(EntityPickupItemEvent e) { if (zablokowany(e.getEntity())) e.setCancelled(true); }
    @EventHandler public void niszcz(BlockBreakEvent e) { if (zablokowany(e.getPlayer())) e.setCancelled(true); }
    @EventHandler public void stawiaj(BlockPlaceEvent e) { if (zablokowany(e.getPlayer())) e.setCancelled(true); }

    // ---------- komendy w swiecie minigry ----------
    @EventHandler(priority = EventPriority.LOWEST)
    public void komendy(PlayerCommandPreprocessEvent e) {
        Player p = e.getPlayer();
        if ((!wSwiecie(p) && !gra(p)) || p.hasPermission("squidgame.admin")) return;
        String cmd = e.getMessage().substring(1).trim().toLowerCase(Locale.ROOT);
        String pierwsza = cmd.split(" ")[0];
        // logowanie musi dzialac, inaczej gracz utknie
        if (List.of("login", "l", "register", "reg").contains(pierwsza)) return;
        e.setCancelled(true);
        if (cmd.equals("spawn") || cmd.equals("wyjscie") || cmd.equals("sg leave") || cmd.equals("squidgame leave")) {
            if (gra(p)) usun(p.getUniqueId(), true);
            else p.teleport(spawn());
        } else {
            msg(p, "Tutaj dziala tylko /wyjscie i /spawn.");
        }
    }

    // ---------- blokady ----------
    private boolean gra(Entity e) { return gracze.contains(e.getUniqueId()); }

    @EventHandler public void quit(PlayerQuitEvent e) { if (gra(e.getPlayer())) usun(e.getPlayer().getUniqueId(), true); }
    @EventHandler public void smierc(PlayerDeathEvent e) { if (gra(e.getEntity())) usun(e.getEntity().getUniqueId(), false); }
    @EventHandler public void obrazenia(EntityDamageEvent e) { if (gra(e.getEntity())) e.setCancelled(true); }
    @EventHandler public void uzycie(PlayerInteractEvent e) {
        if (gra(e.getPlayer()) && (e.getItem() == null || e.getItem().getType() != Material.WRITTEN_BOOK)) e.setCancelled(true);
    }
    @EventHandler public void wyrzut(PlayerDropItemEvent e) { if (gra(e.getPlayer())) e.setCancelled(true); }
    @EventHandler public void elytra(EntityToggleGlideEvent e) { if (e.isGliding() && gra(e.getEntity())) e.setCancelled(true); }
    @EventHandler public void teleport(PlayerTeleportEvent e) {
        var c = e.getCause();
        if (gra(e.getPlayer()) && (c == PlayerTeleportEvent.TeleportCause.ENDER_PEARL
                || c == PlayerTeleportEvent.TeleportCause.CHORUS_FRUIT)) e.setCancelled(true);
    }
    @EventHandler public void linia(PlayerMoveEvent e) {
        // przed startem nie wolno przejsc linii
        if (stan != Stan.ODLICZANIE && stan != Stan.LOBBY) return;
        if (!gra(e.getPlayer()) || e.getTo() == null) return;
        Vector w = e.getTo().toVector().subtract(punkt("start").toVector());
        if (w.setY(0).dot(kierunek()) > 0.5) e.setCancelled(true);
    }
}
