package com.chabagan.ops.app.api;

import com.chabagan.ops.app.incident.RolesConfig;
import com.chabagan.ops.app.store.Actor;
import com.chabagan.ops.core.incident.Permission;
import com.chabagan.ops.core.incident.RoleTable;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * Authorisation for writes (step four of the validation order). The role comes from the X-Role header only, by id or
 * display name; the actor recorded in history carries the canonical role id.
 */
@Component
public class RoleGuard {

    private final RolesConfig config;

    public RoleGuard(RolesConfig config) {
        this.config = config;
    }

    /** Returns the actor with the role id resolved, or throws 403 FORBIDDEN_ROLE naming who holds the permission. */
    public Actor require(Actor who, Permission permission) {
        RoleTable table = config.current();
        var role = table.find(who.role());
        if (role.isPresent() && role.get().permissions().contains(permission)) {
            return new Actor(who.actor(), role.get().id());
        }
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("permission", permission.name().toLowerCase());
        detail.put("roles_with_permission", table.holders(permission));
        detail.put("presented_role", Actor.SYSTEM.role().equals(who.role()) ? null : who.role());
        detail.put("role_known", role.isPresent());
        String why = role.isPresent() ? "Role '" + role.get().id() + "' does not hold the '" + detail.get("permission")
                + "' permission" : "No known role was presented in X-Role: the '" + detail.get("permission")
                + "' permission is required";
        throw new ApiException(ErrorCode.FORBIDDEN_ROLE, why + "; roles that do: " + detail.get("roles_with_permission"),
                detail);
    }

    public RoleTable table() {
        return config.current();
    }
}
