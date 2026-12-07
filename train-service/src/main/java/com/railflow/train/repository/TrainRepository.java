package com.railflow.train.repository;

import com.railflow.train.domain.Train;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface TrainRepository extends JpaRepository<Train, Long> {
    Optional<Train> findByNumber(String number);

    boolean existsByNumber(String number);
}
