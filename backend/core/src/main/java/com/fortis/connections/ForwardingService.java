package com.fortis.connections;

import java.security.SecureRandom;
import java.time.Clock;
import java.util.HexFormat;
import java.util.Locale;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fortis.consent.ConsentService;
import com.fortis.ingestion.ReceiptService;

@Service
public class ForwardingService {

    private static final String PROVIDER = "FORWARDING";
    private static final String SOURCE = "EMAIL_RECEIPT";
    private static final String PURPOSE = "DISCOVERY";
    private final ForwardingAddressRepository addresses;
    private final ForwardingSettings settings;
    private final ConsentService consents;
    private final ReceiptService receipts;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    public ForwardingService(ForwardingAddressRepository addresses, ForwardingSettings settings,
            ConsentService consents, ReceiptService receipts, Clock clock) {
        this.addresses = addresses;
        this.settings = settings;
        this.consents = consents;
        this.receipts = receipts;
        this.clock = clock;
    }

    public record Status(boolean available, boolean enabled, String address) {
    }

    public Status status(UUID userId) {
        if (!settings.ready() || !consents.isActiveForProvider(userId, SOURCE, PURPOSE, PROVIDER)) {
            return new Status(settings.ready(), false, null);
        }
        return addresses.active(userId)
                .map(address -> new Status(true, true, address.alias() + "@" + settings.domain()))
                .orElseGet(() -> new Status(true, false, null));
    }

    @Transactional
    public Status enable(UUID userId) {
        if (!settings.ready()) {
            throw new ForwardingUnavailableException();
        }
        consents.requireActiveForProvider(userId, SOURCE, PURPOSE, PROVIDER);
        ForwardingAddressRepository.Address address = addresses.createIfAbsent(userId, randomAlias(), clock.instant());
        return new Status(true, true, address.alias() + "@" + settings.domain());
    }

    @Transactional
    public void disable(UUID userId) {
        addresses.revokeActive(userId, clock.instant());
        consents.list(userId).stream()
                .filter(consent -> consent.active()
                        && SOURCE.equals(consent.sourceType())
                        && PURPOSE.equals(consent.purpose())
                        && PROVIDER.equals(consent.scope().get("provider")))
                .forEach(consent -> consents.revoke(userId, consent.id()));
    }

    @Transactional
    public boolean accept(String recipient, String messageId, String text) {
        if (!settings.ready()) {
            throw new ForwardingUnavailableException();
        }
        String normalized = recipient == null ? "" : recipient.trim().toLowerCase(Locale.ROOT);
        String suffix = "@" + settings.domain();
        if (!normalized.endsWith(suffix)) {
            return false;
        }
        String alias = normalized.substring(0, normalized.length() - suffix.length());
        if (!alias.matches("^[a-f0-9]{48}$")) {
            return false;
        }
        UUID userId = addresses.userForAlias(alias).orElse(null);
        if (userId == null || !consents.isActiveForProvider(userId, SOURCE, PURPOSE, PROVIDER)) {
            return false;
        }
        receipts.receiveForwarded(userId, messageId, text);
        return true;
    }

    private String randomAlias() {
        byte[] bytes = new byte[24];
        random.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }
}
