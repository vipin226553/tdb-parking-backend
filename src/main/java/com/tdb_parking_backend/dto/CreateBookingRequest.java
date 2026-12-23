package com.tdb_parking_backend.dto;

import com.tdb_parking_backend.model.SalesChannel;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

@Data
@NoArgsConstructor
@Builder
@AllArgsConstructor
public class CreateBookingRequest {

        @NotBlank(message = "must not be blank")
        @Size(min = 2, max = 100, message = "must be between 2 and 100 characters")
        private String pilgrimName;

        @NotBlank(message = "must not be blank")
        @Pattern(
                regexp = "^\\+?[0-9]{10,15}$",
                message = "must contain 10 to 15 digits, optionally prefixed with +"
        )
        private String phoneNumber;

        @Min(value = 1, message = "must be at least 1")
        @Max(value = 100000, message = "must not exceed 100000")
        private Integer spacesBooked;

        @NotEmpty(message = "must contain at least one vehicle registration number")
        @Size(max = 100, message = "must not contain more than 100 vehicles")
        private List<
                @NotBlank(message = "must not be blank")
                @Pattern(
                        regexp = "^[A-Za-z0-9 -]{4,20}$",
                        message = "must be 4 to 20 characters containing letters, digits, spaces, or hyphens"
                )
                        String
                > vehicleRegistrationNumbers;

        private SalesChannel salesChannel;

        public CreateBookingRequest(
                String pilgrimName,
                String phoneNumber,
                Integer spacesBooked,
                List<String> vehicleRegistrationNumbers
        ) {
                this(pilgrimName, phoneNumber, spacesBooked, vehicleRegistrationNumbers, null);
        }
}