package com.zhuoyu.delivery.collaboration.identity;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
public class PhoneNumberNormalizer {

    public String normalizeCorePhone(String value) {
        String compact = compact(value);
        if (compact.startsWith("+")) {
            String digits = compact.substring(1);
            if (validInternationalDigits(digits)) {
                return "+" + digits;
            }
        } else if (compact.matches("1[0-9]{10}")) {
            return "+86" + compact;
        } else if (compact.matches("861[0-9]{10}")) {
            return "+" + compact;
        }
        throw new BusinessException(
            "COLLABORATION_INVITEE_PHONE_INVALID",
            "受邀账号手机号格式无效",
            HttpStatus.BAD_REQUEST
        );
    }

    public String normalizeTencentPhone(String purePhoneNumber, String countryCode) {
        String national = digitsOnly(purePhoneNumber);
        String country = digitsOnly(countryCode);
        boolean valid = country.matches("[1-9][0-9]{0,2}")
            && national.matches("[0-9]{6,14}")
            && country.length() + national.length() <= 15;
        if ("86".equals(country)) {
            valid = national.matches("1[0-9]{10}");
        }
        if (!valid) {
            throw new BusinessException(
                "COLLABORATION_WECHAT_PHONE_REJECTED",
                "微信手机号验证未通过",
                HttpStatus.UNAUTHORIZED
            );
        }
        return "+" + country + national;
    }

    private String compact(String value) {
        if (value == null) {
            return "";
        }
        return value.trim().replaceAll("[\\s()\\-]", "");
    }

    private String digitsOnly(String value) {
        return value == null ? "" : value.trim().replaceAll("[\\s()\\-+]", "");
    }

    private boolean validInternationalDigits(String digits) {
        return digits.matches("[1-9][0-9]{7,14}");
    }
}
