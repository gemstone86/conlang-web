package com.conlangs.web;

import jakarta.servlet.http.HttpSession;
import java.util.Map;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/rune/api")
public class NamesController {
    private final Auth auth;
    private final NamesService names;

    public NamesController(Auth auth, NamesService names) {
        this.auth = auth;
        this.names = names;
    }

    private static String str(Map<String, Object> b, String k) {
        Object v = b == null ? null : b.get(k);
        return v == null ? null : v.toString();
    }

    private static Boolean bool(Map<String, Object> b, String k) {
        Object v = b == null ? null : b.get(k);
        return v == null ? null : v instanceof Boolean x ? x : Boolean.parseBoolean(v.toString());
    }

    private static Integer integer(Map<String, Object> b, String k) {
        Object v = b == null ? null : b.get(k);
        if (v == null || v.toString().isBlank()) return null;
        try { return v instanceof Number n ? n.intValue() : Integer.parseInt(v.toString().trim()); }
        catch (NumberFormatException e) { throw new ApiException(400, "The year must be a whole number."); }
    }

    @GetMapping("/languages/{id}/names")
    public Map<String, Object> get(@PathVariable long id, @RequestParam(required = false) Integer year, HttpSession s) {
        return names.get(auth.viewerUid(s), id, year);
    }

    @PutMapping("/languages/{id}/names/culture")
    public Map<String, Object> culture(@PathVariable long id, @RequestBody Map<String, Object> b, HttpSession s) {
        names.saveCulture(auth.requireUid(s), id, str(b, "description"), str(b, "patterns"), str(b, "notes"));
        return Map.of("ok", true);
    }

    @PostMapping("/languages/{id}/names")
    public Map<String, Object> add(@PathVariable long id, @RequestBody Map<String, Object> b, HttpSession s) {
        return Map.of("id", names.add(auth.requireUid(s), id, str(b, "name"), str(b, "kind"), str(b, "gender"), str(b, "meaning"), str(b, "notes"), bool(b, "frozen"), integer(b, "year")));
    }

    @PostMapping("/languages/{id}/names/bulk")
    public Map<String, Object> bulk(@PathVariable long id, @RequestBody Map<String, Object> b, HttpSession s) {
        return names.bulk(auth.requireUid(s), id, str(b, "text"));
    }

    @PutMapping("/names/{id}")
    public Map<String, Object> update(@PathVariable long id, @RequestBody Map<String, Object> b, HttpSession s) {
        names.update(auth.requireUid(s), id, str(b, "name"), str(b, "kind"), str(b, "gender"), str(b, "meaning"), str(b, "notes"), bool(b, "frozen"), integer(b, "year"));
        return Map.of("ok", true);
    }

    @DeleteMapping("/names/{id}")
    public Map<String, Object> delete(@PathVariable long id, HttpSession s) {
        names.delete(auth.requireUid(s), id);
        return Map.of("ok", true);
    }
}
