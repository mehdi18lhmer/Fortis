package com.fortis.identity;

import jakarta.validation.Valid;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import com.fortis.common.security.CurrentUser;
import com.fortis.identity.ProfileService.Preferences;
import com.fortis.identity.ProfileService.Profile;

@RestController
public class ProfileController {

    private final CurrentUser currentUser;
    private final ProfileService profiles;

    public ProfileController(CurrentUser currentUser, ProfileService profiles) {
        this.currentUser = currentUser;
        this.profiles = profiles;
    }

    @GetMapping("/v1/me")
    public Profile me() {
        return profiles.get(currentUser.id());
    }

    @PutMapping("/v1/me/preferences")
    public Profile preferences(@Valid @RequestBody Preferences request) {
        return profiles.save(currentUser.id(), request);
    }
}
