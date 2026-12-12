package com.salescrm.web.rest;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.salescrm.security.SecurityUtils;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;

/**
 * A signed-in user's own app settings (appearance, board layout, ...). Each user can only read and
 * write their own; the value is any JSON the app wants to remember.
 */
@RestController
@RequestMapping("/api/user-settings")
public class UserSettingResource {

    private static final Pattern KEY = Pattern.compile("^[a-z0-9_.-]{1,60}$");
    private static final int MAX_VALUE_CHARS = 200_000;

    private final DatabaseClient db;
    private final ObjectMapper mapper;

    public UserSettingResource(DatabaseClient db, ObjectMapper mapper) {
        this.db = db;
        this.mapper = mapper;
    }

    private Mono<String> login() {
        return SecurityUtils
            .getCurrentUserLogin()
            .map(String::toLowerCase)
            .switchIfEmpty(Mono.error(new ResponseStatusException(HttpStatus.UNAUTHORIZED)));
    }

    /** Every setting of the current user as {key: value}. */
    @GetMapping("")
    public Mono<Map<String, JsonNode>> getAll() {
        return login()
            .flatMap(user ->
                db
                    .sql("SELECT setting_key, setting_value FROM user_setting WHERE user_login = :u")
                    .bind("u", user)
                    .map((row, meta) -> Map.entry(row.get("setting_key", String.class), row.get("setting_value", String.class)))
                    .all()
                    .collectList()
            )
            .map(entries -> {
                Map<String, JsonNode> out = new LinkedHashMap<>();
                for (Map.Entry<String, String> e : entries) {
                    try {
                        out.put(e.getKey(), mapper.readTree(e.getValue()));
                    } catch (Exception ignored) {
                        // A damaged value is skipped; the app falls back to its default
                    }
                }
                return out;
            });
    }

    /** Body: {"value": <any JSON>}. Saves (or replaces) one setting. */
    @PutMapping("/{key}")
    public Mono<Map<String, Object>> put(@PathVariable String key, @RequestBody JsonNode body) {
        if (!KEY.matcher(key).matches() || body == null || !body.has("value")) {
            return Mono.error(new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid setting"));
        }
        String json = body.get("value").toString();
        if (json.length() > MAX_VALUE_CHARS) {
            return Mono.error(new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "Setting is too large"));
        }
        return login()
            .flatMap(user ->
                db
                    .sql(
                        "INSERT INTO user_setting (user_login, setting_key, setting_value, updated_at) VALUES (:u, :k, :v, now()) " +
                        "ON CONFLICT (user_login, setting_key) DO UPDATE SET setting_value = EXCLUDED.setting_value, updated_at = now()"
                    )
                    .bind("u", user)
                    .bind("k", key)
                    .bind("v", json)
                    .fetch()
                    .rowsUpdated()
            )
            .map(n -> Map.<String, Object>of("saved", true));
    }

    @DeleteMapping("/{key}")
    public Mono<Map<String, Object>> delete(@PathVariable String key) {
        return login()
            .flatMap(user -> db.sql("DELETE FROM user_setting WHERE user_login = :u AND setting_key = :k").bind("u", user).bind("k", key).fetch().rowsUpdated())
            .map(n -> Map.<String, Object>of("deleted", n));
    }
}
