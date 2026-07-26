package com.zhuoyu.delivery.mobile.auth;

import com.zhuoyu.delivery.core.user.domain.UserAccount;
import com.zhuoyu.delivery.core.user.domain.UserAccountType;
import com.zhuoyu.delivery.core.user.repository.UserAccountRepository;
import java.util.regex.Pattern;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

@Component
public class MobilePasswordCredentialVerifier {

    // Unknown accounts still take one bcrypt path, without creating a usable credential.
    private static final String UNKNOWN_ACCOUNT_PASSWORD_HASH =
        "{bcrypt}$2y$10$9TgqM//9ufQQNPKeEUUm1uYKiFlNt8HAc0mvmh0Ozqe6cdsor4sCS";
    private static final Pattern PRODUCTION_PASSWORD_HASH = Pattern.compile(
        "^\\{bcrypt}\\$2[aby]\\$10\\$[./A-Za-z0-9]{53}$"
    );

    private final UserAccountRepository accounts;
    private final PasswordEncoder passwords;

    public MobilePasswordCredentialVerifier(
        UserAccountRepository accounts,
        PasswordEncoder passwords
    ) {
        this.accounts = accounts;
        this.passwords = passwords;
    }

    public UserAccount verify(String rawLoginName, String rawPassword) {
        String loginName = rawLoginName == null ? "" : rawLoginName.trim();
        UserAccount account = accounts.findByUsernameOrPhoneNumber(loginName).orElse(null);
        boolean productionPassword = account != null
            && account.passwordHash() != null
            && PRODUCTION_PASSWORD_HASH.matcher(account.passwordHash()).matches();
        String passwordHash = productionPassword
            ? account.passwordHash()
            : UNKNOWN_ACCOUNT_PASSWORD_HASH;
        boolean matched;
        try {
            matched = passwords.matches(rawPassword == null ? "" : rawPassword, passwordHash);
        } catch (IllegalArgumentException exception) {
            matched = false;
        }
        if (account == null
            || !productionPassword
            || !matched
            || !"ACTIVE".equalsIgnoreCase(account.status())
            || account.accountType() != UserAccountType.COMPANY) {
            throw MobilePasswordLoginFailure.rejected();
        }
        return account;
    }
}
