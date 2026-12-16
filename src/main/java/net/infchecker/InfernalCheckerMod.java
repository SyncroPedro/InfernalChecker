package net.infchecker;

import com.google.gson.*;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.*;
import net.fabricmc.fabric.api.client.item.v1.ItemTooltipCallback;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.*;

public class InfernalCheckerMod implements ClientModInitializer {

    private static final long CACHE_TTL_MS = 20L * 60L * 1000L; // 20 minutes

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_2)
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    private static final ScheduledExecutorService RATE_LIMITER = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "InfChecker-Limiter");
        t.setDaemon(true);
        return t;
    });

    private static final Path CFG = FabricLoader.getInstance().getConfigDir().resolve("inf_checker.properties");
    private static final Pattern JOIN_PATTERN = Pattern.compile("^(?:Party Finder > )?(?:\\[[^\\]]+\\] )?(\\w{1,16}) joined the (?:party\\.|group!.*)$");
    private static final Pattern PF_MEMBER_PATTERN = Pattern.compile("^\\s*(?:\\[[^\\]]+\\]\\s*)?(\\w{1,16})\\s*\\(\\d+\\)\\s*$");

    private record ProfileIdentity(String uuid, String exactName) {}
    private record CachedRuns(String exactName, int runs, long expiresAt) {}
    private record LookupResult(String exactName, int runs) {}

    private static final ConcurrentHashMap UUID_CACHE = new ConcurrentHashMap<>();
    private static final Map<String, CachedRuns> RUNS_CACHE = new ConcurrentHashMap<>();
    private static final Set<String> IN_FLIGHT = ConcurrentHashMap.newKeySet();

    private static String apiKey = "", nameColor = "§b", countColor = "§6§l", labelColor = "§7";
    private static boolean autoEnabled = true;

    // 2 calls/sec token bucket: allows 2 immediate calls when idle, then refills 1 every 500ms
    private static double tokens = 2.0;
    private static long lastRefillMs = System.currentTimeMillis();

    @Override
    public void onInitializeClient() {
        loadCfg();

        // 1. Party Join Chat Listener
        ClientReceiveMessageEvents.GAME.register((msg, overlay) -> {
            if (!autoEnabled || overlay || apiKey.isBlank()) return;
            Matcher m = JOIN_PATTERN.matcher(msg.getString().replaceAll("§.", "").trim());
            if (m.matches() && !m.group(1).equalsIgnoreCase(Minecraft.getInstance().getUser().getName())) {
                lookup(m.group(1), true);
            }
        });

        // 2. Party Finder Tooltip Run Count Injector (Infernal Tier only)
        ItemTooltipCallback.EVENT.register((stack, tooltipContext, tooltipType, lines) -> {
            if (apiKey.isBlank() || lines.size() < 4) return;
            long now = System.currentTimeMillis();
            boolean isInfernal = false;
            boolean inMembers = false;

            for (int i = 1; i < lines.size(); i++) {
                String plain = lines.get(i).getString().replaceAll("§.", "").trim();
                if (plain.equals("Tier: Infernal Tier")) {
                    isInfernal = true;
                    continue;
                }
                if (plain.equals("Members:")) {
                    if (!isInfernal) return; // Skip Basic, Hot, Burning, and Fiery parties
                    inMembers = true;
                    continue;
                }
                if (!inMembers) continue;
                if (plain.isEmpty() || plain.startsWith("Click to")) break;

                Matcher m = PF_MEMBER_PATTERN.matcher(plain);
                if (!m.matches()) continue;

                String player = m.group(1);
                String key = player.toLowerCase();
                CachedRuns cached = RUNS_CACHE.get(key);

                String badge;
                if (cached != null && cached.expiresAt() > now) {
                    badge = cached.runs() >= 0
                            ? String.format(" §8[%s%,d %sRuns§8]", countColor, cached.runs(), labelColor)
                            : " §8[§c?§8]";
                } else {
                    badge = " §8[§7...§8]";
                    if (IN_FLIGHT.add(key)) {
                        fetchRunsWithExactName(player).whenComplete((res, err) -> {
                            if (err == null && res != null) {
                                long exp = System.currentTimeMillis() + CACHE_TTL_MS;
                                CachedRuns entry = new CachedRuns(res.exactName(), res.runs(), exp);
                                RUNS_CACHE.put(key, entry);
                                RUNS_CACHE.put(res.exactName().toLowerCase(), entry);
                            } else {
                                RUNS_CACHE.put(key, new CachedRuns(player, -1, System.currentTimeMillis() + 60_000L));
                            }
                            IN_FLIGHT.remove(key);
                        });
                    }
                }
                lines.set(i, lines.get(i).copy().append(Component.literal(badge)));
            }
        });

        // 3. Client Commands
        ClientCommandRegistrationCallback.EVENT.register((d, r) -> d.register(ClientCommands.literal("inf")
            .executes(c -> printHelp())
            .then(ClientCommands.literal("help").executes(c -> printHelp()))
            .then(ClientCommands.literal("toggle").executes(c -> {
                autoEnabled = !autoEnabled;
                saveCfg();
                chat("§7Auto party lookup: " + (autoEnabled ? "§aENABLED" : "§cDISABLED"));
                return 1;
            }))
            .then(ClientCommands.literal("key").then(ClientCommands.argument("k", StringArgumentType.word()).executes(c -> {
                apiKey = StringArgumentType.getString(c, "k");
                saveCfg();
                chat("§aAPI key saved.");
                return 1;
            })))
            .then(ClientCommands.literal("color")
                .then(ClientCommands.argument("part", StringArgumentType.word())
                    .suggests((c, b) -> {
                        List.of("name", "count", "label").forEach(b::suggest);
                        return b.buildFuture();
                    })
                    .then(ClientCommands.argument("code", StringArgumentType.word()).executes(c -> setColor(
                        StringArgumentType.getString(c, "part"),
                        StringArgumentType.getString(c, "code")
                    )))))
            .then(ClientCommands.argument("player", StringArgumentType.word())
                .suggests((c, b) -> {
                    var conn = Minecraft.getInstance().getConnection();
                    if (conn != null) {
                        String rem = b.getRemaining().toLowerCase();
                        conn.getOnlinePlayers().stream()
                            .map(info -> info.getProfile().name())
                            .filter(n -> n.matches("\\w{1,16}") && n.toLowerCase().startsWith(rem))
                            .forEach(b::suggest);
                    }
                    return b.buildFuture();
                })
                .executes(c -> {
                    lookup(StringArgumentType.getString(c, "player"), false);
                    return 1;
                }))
        ));
    }
    private static int printHelp() {
        chat("""
            §2Infernal Checker Commands:
            §e/inf <player> §7- Check a player's Infernal Kuudra completions
            §e/inf toggle §7- Toggle auto-lookup on party join (%s§7)
            §e/inf color <name|count|label> <code> §7- Customize output colors
            §e/inf key <apikey> §7- Set your Hypixel API key
            §e/inf help §7- Show this command list""".formatted(autoEnabled ? "§aON" : "§cOFF"));
        return 1;
    }

    private static int setColor(String part, String raw) {
        String code = raw.startsWith("&") || raw.startsWith("§") ? raw.replace('&', '§') : "§" + raw;
        switch (part.toLowerCase()) {
            case "name" -> nameColor = code;
            case "count" -> countColor = code;
            case "label" -> labelColor = code;
            default -> {
                chat("§cUse: /inf color <name|count|label> <code e.g. b, 6, a>");
                return 0;
            }
        }
        saveCfg();
        chat(labelColor + "Updated " + part + " color: " + nameColor + "Player" + labelColor + ": " + countColor + "1,234 " + labelColor + "Runs");
        return 1;
    }

    private static void lookup(String player, boolean silent) {
        if (apiKey.isBlank()) {
            if (!silent) chat("§cSet key first: /inf key <key>");
            return;
        }

        CachedRuns cached = RUNS_CACHE.get(player.toLowerCase());
        if (cached != null && cached.expiresAt() > System.currentTimeMillis()) {
            formatAndSend(cached.exactName(), cached.runs());
            return;
        }

        if (!silent) chat("§7Checking §b" + player + "§7...");

        fetchRunsWithExactName(player)
            .thenAccept(res -> {
                long exp = System.currentTimeMillis() + CACHE_TTL_MS;
                CachedRuns entry = new CachedRuns(res.exactName(), res.runs(), exp);
                RUNS_CACHE.put(player.toLowerCase(), entry);
                RUNS_CACHE.put(res.exactName().toLowerCase(), entry);
                formatAndSend(res.exactName(), res.runs());
            })
            .exceptionally(e -> {
                if (!silent) {
                    Throwable cause = e.getCause() != null ? e.getCause() : e;
                    String msg = cause.getMessage() != null ? cause.getMessage() : cause.getClass().getSimpleName();
                    chat("§cError: " + msg);
                }
                return null;
            });
    }

    private static CompletableFuture<LookupResult> fetchRunsWithExactName(String player) {
        return resolveIdentity(player).thenCompose(id -> {
            String url = "https://" + "api.hypixel.net/v2/skyblock/profiles?uuid=" + id.uuid();
            HttpRequest hReq = HttpRequest.newBuilder(URI.create(url))
                    .header("API-Key", apiKey)
                    .timeout(Duration.ofSeconds(8))
                    .build();
            return scheduleHypixelReq(hReq).thenApply(hRes -> new LookupResult(id.exactName(), parse(hRes, id.uuid())));
        });
    }

    private static CompletableFuture<ProfileIdentity> resolveIdentity(String player) {
        String key = player.toLowerCase();

        ProfileIdentity cachedId = (ProfileIdentity) UUID_CACHE.get(key);
        if (cachedId != null) return CompletableFuture.completedFuture(cachedId);

        // 0 ms local tab-list lookup if player is in your current lobby/party
        var conn = Minecraft.getInstance().getConnection();
        if (conn != null) {
            for (var info : conn.getOnlinePlayers()) {
                var prof = info.getProfile();
                if (prof.name().equalsIgnoreCase(player)) {
                    String cleanUuid = prof.id().toString().replace("-", "");
                    ProfileIdentity localId = new ProfileIdentity(cleanUuid, prof.name());
                    UUID_CACHE.put(key, localId);
                    return CompletableFuture.completedFuture(localId);
                }
            }
        }

        String mojangUrl = "https://api.mojang.com/users/profiles/minecraft/" + player;
        HttpRequest mReq = HttpRequest.newBuilder(URI.create(mojangUrl))
                .timeout(Duration.ofSeconds(5))
                .build();
        return HTTP.sendAsync(mReq, HttpResponse.BodyHandlers.ofString()).thenApply(res -> {
            if (res.statusCode() != 200) throw new RuntimeException("Player not found (HTTP " + res.statusCode() + ").");
            JsonObject j = JsonParser.parseString(res.body()).getAsJsonObject();
            ProfileIdentity remoteId = new ProfileIdentity(j.get("id").getAsString(), j.get("name").getAsString());
            UUID_CACHE.put(key, remoteId);
            return remoteId;
        });
    }

    private static synchronized CompletableFuture<HttpResponse<String>> scheduleHypixelReq(HttpRequest req) {
        long now = System.currentTimeMillis();
        tokens = Math.min(2.0, tokens + (now - lastRefillMs) / 500.0);
        lastRefillMs = now;

        long delayMs;
        if (tokens >= 1.0) {
            tokens -= 1.0;
            delayMs = 100L; // 100ms safety buffer on immediate calls
        } else {
            delayMs = Math.max(100L, (long) Math.ceil((1.0 - tokens) * 500.0));
            tokens -= 1.0;
        }

        CompletableFuture<HttpResponse<String>> fut = new CompletableFuture<>();
        RATE_LIMITER.schedule(() -> HTTP.sendAsync(req, HttpResponse.BodyHandlers.ofString()).whenComplete((r, t) -> {
            if (t != null) fut.completeExceptionally(t);
            else fut.complete(r);
        }), delayMs, TimeUnit.MILLISECONDS);
        return fut;
    }


    private static int parse(HttpResponse<String> res, String uuid) {
        if (res.statusCode() != 200) throw new RuntimeException("Hypixel HTTP " + res.statusCode());
        JsonElement pElem = JsonParser.parseString(res.body()).getAsJsonObject().get("profiles");
        if (pElem == null || pElem.isJsonNull()) return -1;

        int best = 0;
        for (JsonElement e : pElem.getAsJsonArray()) {
            JsonObject p = e.getAsJsonObject(), m = p.getAsJsonObject("members");
            if (m == null || !m.has(uuid)) continue;
            int c = 0;
            try {
                c = m.getAsJsonObject(uuid).getAsJsonObject("nether_island_player_data")
                        .getAsJsonObject("kuudra_completed_tiers").get("infernal").getAsInt();
            } catch (Exception ignored) {}
            if (p.has("selected") && p.get("selected").getAsBoolean()) return c;
            if (c >= best) best = c;
        }
        return best;
    }

    private static void formatAndSend(String name, int runs) {
        if (runs < 0) {
            chat(nameColor + name + labelColor + " has no profiles.");
        } else {
            chat(String.format("%s%s%s: %s%,d %sRuns", nameColor, name, labelColor, countColor, runs, labelColor));
        }
    }

    private static void chat(String s) {
        Minecraft mc = Minecraft.getInstance();
        mc.execute(() -> {
            if (mc.player != null) mc.player.sendSystemMessage(Component.literal("§2[INF] §r" + s));
        });
    }

    private static void loadCfg() {
        try {
            if (!Files.exists(CFG)) return;
            for (String l : Files.readAllLines(CFG)) {
                String[] kv = l.split("=", 2);
                if (kv.length < 2) continue;
                switch (kv[0]) {
                    case "key" -> apiKey = kv[1];
                    case "name" -> nameColor = kv[1];
                    case "count" -> countColor = kv[1];
                    case "label" -> labelColor = kv[1];
                    case "auto" -> autoEnabled = Boolean.parseBoolean(kv[1]);
                }
            }
        } catch (Exception ignored) {}
    }

    private static void saveCfg() {
        try {
            Files.writeString(CFG, String.join("\n",
                "key=" + apiKey,
                "name=" + nameColor,
                "count=" + countColor,
                "label=" + labelColor,
                "auto=" + autoEnabled
            ));
        } catch (Exception ignored) {}
    }
}
