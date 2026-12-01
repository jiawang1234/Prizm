package com.prizm.campaign.repository;

import com.prizm.campaign.model.Voucher;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface VoucherRepository extends JpaRepository<Voucher, Long> {

    Voucher findByCode(String code);

    // Locks the voucher row so its status is read fresh and two requests
    // can't redeem the same code.
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select v from Voucher v where v.code = :code")
    Voucher findByCodeForUpdate(@Param("code") String code);

    List<Voucher> findByCampaignId(Long campaignId);
}
