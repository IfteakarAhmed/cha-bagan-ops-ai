package com.chabagan.ops.core.incident;

import static org.assertj.core.api.Assertions.assertThat;

import com.chabagan.ops.core.incident.RoleTable.Role;
import java.util.EnumSet;
import java.util.List;
import org.junit.jupiter.api.Test;

class RoleTableTest {

    private final RoleTable table = new RoleTable(List.of(
            new Role("sre_oncall", "SRE on call", EnumSet.of(Permission.CLOSE, Permission.PLAN)),
            new Role("auto_agent", "auto-agent", EnumSet.of(Permission.PLAN))));

    @Test
    void aRoleIsFoundByIdOrDisplayNameIgnoringCaseAndSeparators() {
        assertThat(table.find("sre_oncall")).isPresent();
        assertThat(table.find("SRE on call")).isPresent();
        assertThat(table.find("sre-on-call").orElseThrow().id()).isEqualTo("sre_oncall");
        assertThat(table.find("auto-agent").orElseThrow().id()).isEqualTo("auto_agent");
        assertThat(table.find("Auto Agent").orElseThrow().id()).isEqualTo("auto_agent");
        assertThat(table.find("sre")).isEmpty();
        assertThat(table.find(null)).isEmpty();
        assertThat(table.find(" ")).isEmpty();
    }

    @Test
    void holdersListsTheRolesThatMayDoIt() {
        assertThat(table.holders(Permission.CLOSE)).containsExactly("sre_oncall");
        assertThat(table.holders(Permission.PLAN)).containsExactly("sre_oncall", "auto_agent");
        assertThat(table.holders(Permission.RESET)).isEmpty();
    }
}
