package com.railflow.train.repository;

import com.railflow.train.domain.Station;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface StationRepository extends JpaRepository<Station, Long> {
    Optional<Station> findByCode(String code);

    @Query("select s from Station s where lower(s.code) like lower(concat(:q, '%')) "
            + "or lower(s.name) like lower(concat('%', :q, '%')) or lower(s.city) like lower(concat('%', :q, '%')) "
            + "order by s.name")
    List<Station> search(String q);
}
