package com.fortis.privacy;

import java.util.UUID;

/** Published inside the erase transaction (listeners run in it, so they commit or roll back together). */
public record AccountErased(UUID userId) {
}
