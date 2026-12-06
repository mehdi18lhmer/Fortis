package com.fortis.connections;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "fortis.tokens.rotation.run-on-startup", havingValue = "true")
public class TokenKeyRotationRunner implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(TokenKeyRotationRunner.class);
    private static final int BATCH_SIZE = 100;

    private final EncryptedTokenVault vault;

    public TokenKeyRotationRunner(EncryptedTokenVault vault) {
        this.vault = vault;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!vault.ready()) {
            throw new IllegalStateException("Active token encryption key not configured");
        }

        int total = 0;
        int rotated;
        do {
            rotated = vault.rotateBatch(BATCH_SIZE);
            total += rotated;
        } while (rotated > 0);

        log.info("OAuth token key rotation completed; {} secrets re-encrypted.", total);
    }
}
