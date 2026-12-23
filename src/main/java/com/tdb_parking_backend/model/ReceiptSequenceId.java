package com.tdb_parking_backend.model;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class ReceiptSequenceId implements Serializable {

    private String groundCode;
    private String financialYear;
}
