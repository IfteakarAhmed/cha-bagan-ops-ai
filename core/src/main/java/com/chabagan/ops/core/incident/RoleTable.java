package com.chabagan.ops.core.incident;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** Who may do what. A role is found by its id or its display name ("sre_oncall" and "SRE on call" are one role). */
public final class RoleTable {

    /** One role: stable id, display name and the permissions it holds. */
    public record Role(String id, String displayName, Set<Permission> permissions) {
    }

    private final Map<String, Role> byKey = new LinkedHashMap<>();
    private final List<Role> roles;

    public RoleTable(List<Role> roles) {
        this.roles = List.copyOf(roles);
        for (Role r : roles) {
            byKey.put(key(r.id()), r);
            byKey.put(key(r.displayName()), r);
        }
    }

    public List<Role> roles() {
        return roles;
    }

    /** Case, spaces, dashes and underscores are ignored when matching. */
    public Optional<Role> find(String idOrName) {
        return idOrName == null ? Optional.empty() : Optional.ofNullable(byKey.get(key(idOrName)));
    }

    /** The ids of the roles that hold a permission. */
    public List<String> holders(Permission permission) {
        List<String> out = new ArrayList<>();
        for (Role r : roles) {
            if (r.permissions().contains(permission)) {
                out.add(r.id());
            }
        }
        return out;
    }

    private static String key(String s) {
        return s.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
    }
}
