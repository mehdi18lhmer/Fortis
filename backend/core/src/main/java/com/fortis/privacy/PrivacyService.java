package com.fortis.privacy;

import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fortis.users.UserRepository;

/** Deletes all current relational account data in one transaction; owned outbox rows cascade too. */
@Service
public class PrivacyService {

    private final UserRepository users;

    public PrivacyService(UserRepository users) {
        this.users = users;
    }

    @Transactional
    public void deleteAccountData(UUID userId) {
        users.deleteAccount(userId);
    }
}
