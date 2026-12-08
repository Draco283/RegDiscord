package ru.example.regdiscord;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.logging.Level;

public final class LinkApiServer {

    private static final Gson GSON = new Gson();
    private static final int MAX_BODY_BYTES = 4096;

    private final Main plugin;
    private HttpServer server;
    private ExecutorService executor;
    private String secret;

    public LinkApiServer(Main plugin) {
        this.plugin = plugin;
    }

    public void start() {
        if (server != null) {
            return;
        }

        String configuredSecret = plugin.getConfig().getString("api.secret", "");
        secret = configuredSecret == null ? "" : configuredSecret.trim();
        if (secret.isEmpty() || secret.equals("CHANGE_ME")) {
            plugin.getLogger().severe("api.secret не настроен. HTTP API не запущен, вход на сервер невозможен.");
            return;
        }

        String bind = plugin.getConfig().getString("api.bind", "127.0.0.1");
        if (bind == null || bind.isBlank()) {
            bind = "127.0.0.1";
        }
        int port = plugin.getConfig().getInt("api.port", 8765);
        if (port < 1 || port > 65535) {
            plugin.getLogger().severe("api.port должен быть от 1 до 65535.");
            return;
        }

        try {
            server = HttpServer.create(new InetSocketAddress(bind, port), 0);
            executor = Executors.newFixedThreadPool(2, runnable -> {
                Thread thread = new Thread(runnable, "RegDiscord-API");
                thread.setDaemon(true);
                return thread;
            });
            server.setExecutor(executor);
            server.createContext("/api/link", this::handleLink);
            server.start();
            plugin.getLogger().info("HTTP API слушает " + bind + ":" + port + ".");
            if (bind.equals("0.0.0.0") || bind.equals("::")) {
                plugin.getLogger().warning("HTTP API доступен извне. Используйте firewall и HTTPS-прокси.");
            }
        } catch (IOException | IllegalArgumentException exception) {
            plugin.getLogger().log(Level.SEVERE, "Не удалось запустить HTTP API", exception);
            stop();
        }
    }

    public void stop() {
        HttpServer current = server;
        server = null;
        if (current != null) {
            current.stop(0);
        }
        if (executor != null) {
            executor.shutdownNow();
            executor = null;
        }
    }

    private void handleLink(HttpExchange exchange) throws IOException {
        try {
            if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendError(exchange, 405, "METHOD_NOT_ALLOWED", "Используйте POST.");
                return;
            }
            if (!isAuthorized(exchange)) {
                sendError(exchange, 401, "UNAUTHORIZED", "Неверный секрет.");
                return;
            }
            String contentType = exchange.getRequestHeaders().getFirst("Content-Type");
            if (contentType == null || !contentType.toLowerCase(Locale.ROOT).startsWith("application/json")) {
                sendError(exchange, 415, "UNSUPPORTED_MEDIA_TYPE", "Ожидается application/json.");
                return;
            }

            byte[] body = readBody(exchange);
            if (body.length > MAX_BODY_BYTES) {
                sendError(exchange, 413, "PAYLOAD_TOO_LARGE", "Слишком большое тело запроса.");
                return;
            }

            LinkRequest request;
            try {
                request = GSON.fromJson(new String(body, StandardCharsets.UTF_8), LinkRequest.class);
            } catch (JsonParseException exception) {
                sendError(exchange, 400, "BAD_REQUEST", "Некорректный JSON.");
                return;
            }
            if (request == null || request.code() == null || request.code().isBlank()
                || request.discordId() == null || !request.discordId().matches("\\d{15,21}")) {
                sendError(exchange, 400, "BAD_REQUEST", "Нужны code и корректный discordId.");
                return;
            }
            if (request.age() != null && (request.age() < 1 || request.age() > 120)) {
                sendError(exchange, 400, "BAD_REQUEST", "Возраст должен быть от 1 до 120.");
                return;
            }

            AuthService.LinkResult result = plugin.auth().link(request.code(), request.discordId(), request.age());
            boolean completed = false;
            if (result.status() == AuthService.LinkStatus.OK && result.uuid() != null) {
                completed = plugin.joinGate().linked(result.uuid());
            }

            JsonObject response = new JsonObject();
            response.addProperty("status", result.status().name());
            response.addProperty("message", message(result.status()));
            if (result.status() == AuthService.LinkStatus.OK) {
                response.addProperty("completed", completed);
            }
            sendJson(exchange, statusCode(result.status()), response);
        } catch (Exception exception) {
            plugin.getLogger().log(Level.SEVERE, "Ошибка обработки HTTP-запроса привязки", exception);
            try {
                sendError(exchange, 500, "INTERNAL_ERROR", "Внутренняя ошибка.");
            } catch (IOException ignored) {
                // Ответ уже мог быть отправлен.
            }
        } finally {
            exchange.close();
        }
    }

    private boolean isAuthorized(HttpExchange exchange) {
        String header = exchange.getRequestHeaders().getFirst("Authorization");
        String provided = header != null && header.startsWith("Bearer ")
            ? header.substring("Bearer ".length())
            : "";
        return MessageDigest.isEqual(
            secret.getBytes(StandardCharsets.UTF_8),
            provided.getBytes(StandardCharsets.UTF_8)
        );
    }

    private static byte[] readBody(HttpExchange exchange) throws IOException {
        try (InputStream input = exchange.getRequestBody()) {
            return input.readNBytes(MAX_BODY_BYTES + 1);
        }
    }

    private static void sendError(HttpExchange exchange, int status, String code, String message) throws IOException {
        JsonObject response = new JsonObject();
        response.addProperty("status", code);
        response.addProperty("message", message);
        sendJson(exchange, status, response);
    }

    private static void sendJson(HttpExchange exchange, int status, JsonObject response) throws IOException {
        byte[] body = GSON.toJson(response).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(status, body.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(body);
        }
    }

    private static int statusCode(AuthService.LinkStatus status) {
        return switch (status) {
            case OK -> 200;
            case INVALID_CODE, NOT_REGISTERED -> 404;
            case EXPIRED_CODE -> 410;
            case ALREADY_LINKED, DISCORD_ALREADY_LINKED -> 409;
        };
    }

    private static String message(AuthService.LinkStatus status) {
        return switch (status) {
            case OK -> "Minecraft-аккаунт привязан.";
            case INVALID_CODE -> "Код не найден.";
            case EXPIRED_CODE -> "Код истёк.";
            case NOT_REGISTERED -> "Minecraft-аккаунт не найден.";
            case ALREADY_LINKED -> "Minecraft-аккаунт уже привязан к Discord.";
            case DISCORD_ALREADY_LINKED -> "Этот Discord уже привязан к другому Minecraft-аккаунту.";
        };
    }

    private record LinkRequest(String code, String discordId, Integer age) {
    }
}
