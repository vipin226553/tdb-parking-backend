package com.tdb_parking_backend.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;
import lombok.ToString;
import org.springframework.data.domain.Persistable;

import java.io.Serializable;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Entity
@IdClass(ReceiptSequenceId.class)
@Table(name = "receipt_sequences")
public class ReceiptSequence implements Persistable<ReceiptSequenceId>, Serializable {

    @Id
    @Column(name = "ground_code", nullable = false, length = 10)
    private String groundCode;

    @Id
    @Column(name = "financial_year", nullable = false, length = 7)
    private String financialYear;

    @Builder.Default
    @Column(name = "last_value", nullable = false)
    private Long lastValue = 0L;

    @Transient
    @Builder.Default
    @ToString.Exclude
    @EqualsAndHashCode.Exclude
    private boolean isNew = true;

    public ReceiptSequence(String groundCode, String financialYear, Long lastValue) {
        this.groundCode = groundCode;
        this.financialYear = financialYear;
        this.lastValue = lastValue;
        this.isNew = true;
    }

    @Override
    public ReceiptSequenceId getId() {
        return new ReceiptSequenceId(this.groundCode, this.financialYear);
    }

    @Override
    public boolean isNew() {
        return this.isNew;
    }

    @PostLoad
    @PostPersist
    void markNotNew() {
        this.isNew = false;
    }

    public long nextSequence() {
        this.lastValue = this.lastValue + 1L;
        return this.lastValue;
    }
}
