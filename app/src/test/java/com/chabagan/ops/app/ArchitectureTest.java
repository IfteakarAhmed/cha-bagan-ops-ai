package com.chabagan.ops.app;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Hexagonal boundary (CLAUDE.md, architecture rules). The pure domain module {@code core} imports no framework, no
 * driver and nothing from {@code app}. One test per rule, so a failure names exactly the rule that broke. The second half
 * checks that every port of the statement's list is declared in core, and that an adapter in app implements it.
 */
@AnalyzeClasses(packages = "com.chabagan.ops", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {

    private static final String CORE = "com.chabagan.ops.core..";

    // ------------------------------------------------------------------ what core must not import

    @ArchTest
    static final ArchRule core_does_not_import_spring =
            noClasses().that().resideInAPackage(CORE)
                    .should().dependOnClassesThat().resideInAnyPackage("org.springframework..")
                    .because("core is pure Java: no Spring, no annotations that need a container");

    @ArchTest
    static final ArchRule core_does_not_import_jdbc_or_a_database_library =
            noClasses().that().resideInAPackage(CORE)
                    .should().dependOnClassesThat().resideInAnyPackage("java.sql..", "javax.sql..", "jakarta.persistence..",
                            "javax.persistence..", "org.hibernate..", "org.postgresql..", "com.zaxxer.hikari..", "org.flywaydb..",
                            "org.jooq..", "org.apache.ibatis..")
                    .because("storage is an adapter; core talks to it only through a port");

    @ArchTest
    static final ArchRule core_does_not_import_an_http_client_or_server =
            noClasses().that().resideInAPackage(CORE)
                    .should().dependOnClassesThat().resideInAnyPackage("java.net.http..", "org.apache.http..", "org.apache.hc..",
                            "okhttp3..", "retrofit2..", "feign..", "io.netty..", "io.vertx..", "jakarta.servlet..",
                            "javax.servlet..", "jakarta.ws.rs..", "org.glassfish.jersey..")
                    .orShould().dependOnClassesThat().haveFullyQualifiedName("java.net.HttpURLConnection")
                    .because("network calls are adapters; core never opens a connection");

    @ArchTest
    static final ArchRule core_does_not_import_an_llm_sdk =
            noClasses().that().resideInAPackage(CORE)
                    .should().dependOnClassesThat().resideInAnyPackage("com.anthropic..", "com.openai..", "dev.langchain4j..",
                            "org.springframework.ai..", "com.google.genai..", "com.google.cloud.vertexai..",
                            "com.azure.ai..", "software.amazon.awssdk.services.bedrock..", "ai.djl..", "io.github.ollama4j..",
                            "com.theokanyo..", "com.cohere..", "com.mistral..")
                    .because("the model is behind the Reasoning port; core only sees raw text and guardrails");

    @ArchTest
    static final ArchRule core_does_not_import_a_git_library =
            noClasses().that().resideInAPackage(CORE)
                    .should().dependOnClassesThat().resideInAnyPackage("org.eclipse.jgit..", "org.kohsuke.github..",
                            "org.gitlab4j..", "com.jcraft..", "org.tmatesoft..")
                    .because("opening a pull request is a Remediation adapter's job");

    @ArchTest
    static final ArchRule core_does_not_import_a_kubernetes_library =
            noClasses().that().resideInAPackage(CORE)
                    .should().dependOnClassesThat().resideInAnyPackage("io.kubernetes..", "io.fabric8..", "com.marcnuri..",
                            "io.argoproj..", "io.istio..")
                    .because("the cluster is reached only through the Remediation port");

    @ArchTest
    static final ArchRule core_does_not_import_the_app_module =
            noClasses().that().resideInAPackage(CORE)
                    .should().dependOnClassesThat().resideInAnyPackage("com.chabagan.ops.app..")
                    .because("dependencies point inward: app depends on core, never the other way");

    @ArchTest
    static final ArchRule core_does_not_import_an_adapter_package =
            noClasses().that().resideInAPackage(CORE)
                    .should().dependOnClassesThat().resideInAnyPackage("..adapter..")
                    .because("an adapter is outside the hexagon");

    // ------------------------------------------------------------------ the ports

    /** Statement name of the port (Section 19) -> the interface in core that is that port. */
    private static final Map<String, String> DRIVEN = new LinkedHashMap<>();
    private static final Map<String, String> DRIVING = new LinkedHashMap<>();

    static {
        DRIVEN.put("MetricsQuery", "com.chabagan.ops.core.observe.MetricsQuery");
        DRIVEN.put("LogQuery", "com.chabagan.ops.core.observe.LogQuery");
        DRIVEN.put("TraceQuery", "com.chabagan.ops.core.observe.TraceQuery");
        DRIVEN.put("ChangeEvent", "com.chabagan.ops.core.observe.ChangeEventSource"); // ChangeEvent itself is the record it returns
        DRIVEN.put("Remediation", "com.chabagan.ops.core.remediation.Remediation");
        DRIVEN.put("Reasoning", "com.chabagan.ops.core.agent.AiReasoner");
        DRIVEN.put("Notification", "com.chabagan.ops.core.notify.Notification");
        DRIVEN.put("AuditStore", "com.chabagan.ops.core.audit.AuditStore");
        DRIVEN.put("Clock", "com.chabagan.ops.core.observe.Clock");
        DRIVING.put("IncidentCommand", "com.chabagan.ops.core.incident.IncidentCommand");
    }

    @ArchTest
    static void every_port_is_an_interface_declared_in_core(JavaClasses classes) {
        Map<String, String> all = new LinkedHashMap<>(DRIVEN);
        all.putAll(DRIVING);
        all.forEach((name, type) -> {
            assertThat(classes.contain(type)).as("port %s: %s is declared", name, type).isTrue();
            JavaClass port = classes.get(type);
            assertThat(port.isInterface()).as("port %s (%s) is an interface", name, type).isTrue();
            assertThat(port.getPackageName()).as("port %s lives in core", name).startsWith("com.chabagan.ops.core.");
        });
    }

    @ArchTest
    static void every_port_has_an_adapter_in_app(JavaClasses classes) {
        Map<String, String> all = new LinkedHashMap<>(DRIVEN);
        all.putAll(DRIVING);
        all.forEach((name, type) -> {
            List<String> adapters = classes.stream()
                    .filter(c -> c.getPackageName().startsWith("com.chabagan.ops.app") && !c.isInterface()
                            && c.getAllRawInterfaces().stream().anyMatch(i -> i.getName().equals(type)))
                    .map(JavaClass::getSimpleName).toList();
            assertThat(adapters).as("port %s (%s) has an implementation in app", name, type).isNotEmpty();
        });
    }

    @ArchTest
    static final ArchRule notification_adapters_live_in_the_notify_package =
            classes().that().resideInAPackage("com.chabagan.ops.app..").and().areNotInterfaces()
                    .and().implement(com.chabagan.ops.core.notify.Notification.class)
                    .should().resideInAPackage("com.chabagan.ops.app.notify..")
                    .because("notification adapters live in one place so the channel can be swapped by configuration");
}
