package com.railflow.train.repository;

import com.railflow.train.domain.TrainRun;
import java.time.LocalDate;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface TrainRunRepository extends JpaRepository<TrainRun, Long> {
    Optional<TrainRun> findByTrainIdAndRunDate(Long trainId, LocalDate runDate);

    boolean existsByTrainIdAndRunDate(Long trainId, LocalDate runDate);

    @Query("select r from TrainRun r join fetch r.train t where r.id = :id")
    Optional<TrainRun> findWithTrain(Long id);
}
