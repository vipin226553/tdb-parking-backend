package com.tdb_parking_backend.service;

import com.tdb_parking_backend.model.ReceiptSequence;
import com.tdb_parking_backend.repository.ReceiptSequenceRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class ReceiptSequenceBootstrapService {

    private final ReceiptSequenceRepository receiptSequenceRepository;

    @Transactional
    public void insertInitialRow(String groundCode, String financialYear) {
        receiptSequenceRepository.saveAndFlush(new ReceiptSequence(groundCode, financialYear, 0L));
    }
}
