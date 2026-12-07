package com.nexaplatform.dropshipping.api.dto.out;

import lombok.Builder;
import lombok.Value;

/**
 * Address block of the authenticated user's order detail. Field names mirror the
 * legacy {@code OrderAddressView} record the controller exposed.
 */
@Value
@Builder
public class MeOrderAddressDtoOut {

    String fullName;
    String phone;
    String email;
    String line1;
    String houseNumber;
    String line2;
    String city;
    String state;
    String postalCode;
    String country;
}
