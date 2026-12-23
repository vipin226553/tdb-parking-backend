package com.tdb_parking_backend.dto;

import com.fasterxml.jackson.annotation.JsonFormat;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDate;
import java.time.LocalTime;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CreateParkingWindowRequest {

        @NotBlank(message = "must not be blank")
        @Size(max = 100, message = "must not exceed 100 characters")
        private String groundName;

        @Pattern(
                regexp = "^[A-Za-z0-9]{2,10}$",
                message = "must be 2 to 10 alphanumeric characters"
        )
        private String groundCode;

        @NotNull(message = "must not be null")
        @JsonFormat(pattern = "yyyy-MM-dd")
        private LocalDate date;

        @NotNull(message = "must not be null")
        @JsonFormat(pattern = "HH:mm")
        private LocalTime startTime;

        @NotNull(message = "must not be null")
        @Min(value = 1, message = "must be at least 1")
        @Max(value = 100000, message = "must not exceed 100000")
        private Integer capacity;

        public CreateParkingWindowRequest(
                String groundName,
                LocalDate date,
                LocalTime startTime,
                Integer capacity
        ) {
                this(groundName, null, date, startTime, capacity);
        }
}