package ru.example.regdiscord;

import java.security.SecureRandom;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

public final class AuthService {

    public enum RegisterResult {
        OK,
        ALREADY_REGISTERED,
        TOO_SHORT,
        TOO_LONG,
        MISMATCH
    }

    public enum LoginResult {
        OK,
        NO_ACCOUNT,
        WRONG_PASSWORD
    }

    public enum LinkStatus {
        OK,
        INVALID_CODE,
        EXPIRED_CODE,
        NOT_REGISTERED,
        ALREADY_LINKED,
        DISCORD_ALREADY_LINKED
    }

    public record LinkResult(LinkStatus status, UUID uuid) {
    }

    private static final String ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private static final int CODE_LENGTH = 6;
    private static final int MIN_PASSWORD_LENGTH = 4;
    private static final int MAX_PASSWORD_LENGTH = 64;

    private record Code(UUID uuid, long expiresAt) {
    }

    private final PlayerStore store;
    private final long codeTtlMillis;
    private final SecureRandom random = new SecureRandom();
    private final Map<String, Code> codes = new HashMap<>();
    private final Map<UUID, String> codeByUuid = new HashMap<>();

    public AuthService(PlayerStore store, long codeTtlSeconds) {
        this.store = store;
        this.codeTtlMillis = Math.max(1, codeTtlSeconds) * 1000L;
    }

    public synchronized boolean hasAccount(UUID uuid) {
        return store.get(uuid) != null;
    }

    public synchronized boolean isLinked(UUID uuid) {
        PlayerData playerData = store.get(uuid);
        return playerData != null && playerData.discordId != null;
    }

    public synchronized RegisterResult register(UUID uuid, String password, String confirmation) {
        if (store.get(uuid) != null) {
            return RegisterResult.ALREADY_REGISTERED;
        }
        if (password == null || password.length() < MIN_PASSWORD_LENGTH) {
            return RegisterResult.TOO_SHORT;
        }
        if (password.length() > MAX_PASSWORD_LENGTH) {
            return RegisterResult.TOO_LONG;
        }
        if (!password.equals(confirmation)) {
            return RegisterResult.MISMATCH;
        }
        PlayerData playerData = new PlayerData();
        playerData.password = PlayerStore.hash(password);
        store.put(uuid, playerData);
        return RegisterResult.OK;
    }

    public synchronized LoginResult login(UUID uuid, String password) {
        PlayerData playerData = store.get(uuid);
        if (playerData == null || playerData.password == null) {
            return LoginResult.NO_ACCOUNT;
        }
        return PlayerStore.verify(password == null ? "" : password, playerData.password)
            ? LoginResult.OK
            : LoginResult.WRONG_PASSWORD;
    }

    public synchronized String issueCode(UUID uuid) {
        if (store.get(uuid) == null) {
            return null;
        }
        removeCodeFor(uuid);
        String code;
        do {
            code = randomCode();
        } while (codes.containsKey(code));
        codes.put(code, new Code(uuid, System.currentTimeMillis() + codeTtlMillis));
        codeByUuid.put(uuid, code);
        return code;
    }

    public synchronized String currentCode(UUID uuid) {
        String code = codeByUuid.get(uuid);
        if (code == null) {
            return null;
        }
        Code entry = codes.get(code);
        if (entry == null || entry.expiresAt() <= System.currentTimeMillis()) {
            removeCode(code, uuid);
            return null;
        }
        return code;
    }

    public synchronized LinkResult link(String rawCode, String discordId, Integer age) {
        String code = normalizeCode(rawCode);
        if (code.isEmpty() || discordId == null || discordId.isBlank()) {
            return new LinkResult(LinkStatus.INVALID_CODE, null);
        }
        Code entry = codes.get(code);
        if (entry == null) {
            return new LinkResult(LinkStatus.INVALID_CODE, null);
        }
        if (entry.expiresAt() <= System.currentTimeMillis()) {
            removeCode(code, entry.uuid());
            return new LinkResult(LinkStatus.EXPIRED_CODE, null);
        }
        PlayerData playerData = store.get(entry.uuid());
        if (playerData == null) {
            removeCode(code, entry.uuid());
            return new LinkResult(LinkStatus.NOT_REGISTERED, null);
        }
        if (playerData.discordId != null) {
            return new LinkResult(LinkStatus.ALREADY_LINKED, entry.uuid());
        }
        if (store.isDiscordIdUsed(discordId)) {
            return new LinkResult(LinkStatus.DISCORD_ALREADY_LINKED, entry.uuid());
        }
        playerData.discordId = discordId;
        if (age != null) {
            playerData.age = age;
        }
        store.put(entry.uuid(), playerData);
        removeCode(code, entry.uuid());
        return new LinkResult(LinkStatus.OK, entry.uuid());
    }

    public synchronized void cleanupExpired() {
        long now = System.currentTimeMillis();
        codes.entrySet().removeIf(entry -> {
            if (entry.getValue().expiresAt() <= now) {
                codeByUuid.remove(entry.getValue().uuid(), entry.getKey());
                return true;
            }
            return false;
        });
    }

    public long codeTtlSeconds() {
        return codeTtlMillis / 1000L;
    }

    private void removeCodeFor(UUID uuid) {
        String oldCode = codeByUuid.remove(uuid);
        if (oldCode != null) {
            codes.remove(oldCode);
        }
    }

    private void removeCode(String code, UUID uuid) {
        codes.remove(code);
        codeByUuid.remove(uuid, code);
    }

    private String randomCode() {
        StringBuilder builder = new StringBuilder(CODE_LENGTH);
        for (int i = 0; i < CODE_LENGTH; i++) {
            builder.append(ALPHABET.charAt(random.nextInt(ALPHABET.length())));
        }
        return builder.toString();
    }

    private static String normalizeCode(String code) {
        if (code == null) {
            return "";
        }
        return code.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", "");
    }
}
