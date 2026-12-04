package com.chabagan.ops.app.ingest.directory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DirectoryServiceTest {

    private static final String ONE = """
            services:
              - { id: fx-rates-service, owner: TEAM-PLATFORM, edge_path: true }
              - { id: fx-rates-cache, owner: TEAM-PLATFORM, edge_path: false }
            objects:
              - { kind: DestinationRule, name: ledger-service, repository: infra/mesh, path: destinationrules/ledger-service.yaml }
            """;

    @Test
    void lookupsAreExactSoSimilarNamesAreNeverMerged(@TempDir Path dir) throws Exception {
        Path f = dir.resolve("directory.yaml");
        Files.writeString(f, ONE);
        Directory d = new DirectoryService(f.toString()).current();
        assertThat(d.knowsService("fx-rates-service")).isTrue();
        assertThat(d.knowsService("fx-rates-cache")).isTrue();
        assertThat(d.knowsService("fx-rates")).isFalse();
        assertThat(d.knowsService("fx-rates-svc")).isFalse();
        assertThat(d.knowsObject("infra/mesh", "destinationrules/ledger-service.yaml", "DestinationRule", "ledger-service")).isTrue();
        assertThat(d.knowsObject("infra/mesh", "destinationrules/ledger-service.yaml", "DestinationRule", "ledger-service-canary")).isFalse();
        assertThat(d.knowsPath("destinationrules/ledger-service.yaml")).isTrue();
        assertThat(d.knowsPath("destinationrules/ledger.yaml")).isFalse();
    }

    @Test
    void editsApplyWithoutARestartAndABrokenEditKeepsTheLastGoodDirectory(@TempDir Path dir) throws Exception {
        Path f = dir.resolve("directory.yaml");
        Files.writeString(f, ONE);
        DirectoryService svc = new DirectoryService(f.toString());
        String before = svc.current().fingerprint();
        assertThat(svc.current().knowsService("kyc-service")).isFalse();

        Files.writeString(f, ONE.replace("services:\n", "services:\n  - { id: kyc-service, owner: TEAM-RISK, edge_path: true }\n"));
        Files.setLastModifiedTime(f, FileTime.fromMillis(System.currentTimeMillis() + 5000));
        assertThat(svc.current().knowsService("kyc-service")).isTrue();
        assertThat(svc.current().fingerprint()).isNotEqualTo(before);

        Files.writeString(f, "services: [ not: valid: yaml");
        Files.setLastModifiedTime(f, FileTime.fromMillis(System.currentTimeMillis() + 10000));
        assertThat(svc.current().knowsService("kyc-service")).isTrue(); // last good kept
    }

    @Test
    void missingOrBrokenFileAtStartupFailsFast(@TempDir Path dir) {
        assertThatThrownBy(() -> new DirectoryService(dir.resolve("nope.yaml").toString()))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("service directory");
    }
}
