package com.acme.pay.repository;

import com.acme.pay.entity.DailyMerchantStatsEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;

public interface DailyMerchantStatsRepository extends JpaRepository<DailyMerchantStatsEntity, UUID> {

    Optional<DailyMerchantStatsEntity> findByMerchantIdAndDay(String merchantId, LocalDate day);
}
