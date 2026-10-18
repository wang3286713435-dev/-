package com.zhuoyu.delivery.mobile.messaging;

public interface MobileNotificationPreferencePort {

    Preference find(Long userId);

    Preference update(Long userId, boolean enabled);

    static MobileNotificationPreferencePort unavailable() {
        return new MobileNotificationPreferencePort() {
            @Override
            public Preference find(Long userId) {
                return new Preference(false, false);
            }

            @Override
            public Preference update(Long userId, boolean enabled) {
                return new Preference(enabled, false);
            }
        };
    }

    record Preference(boolean enabled, boolean providerSubjectBound) {
    }
}
