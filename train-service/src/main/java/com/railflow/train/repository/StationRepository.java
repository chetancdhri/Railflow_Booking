package com.railflow.train.repository;

import com.railflow.train.domain.Station;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface StationRepository extends JpaRepository<Station, Long> {
    Optional<Station> findByCode(String code);

    /**
     * Autocomplete ranked the way people type: exact code, code prefix, name/city prefix, then substring; shorter
     * names first within a rank so "Delhi" beats "Delhi Kishanganj".
     */
    @Query(value = "select * from stations s where lower(s.code) like lower(:q) || '%' "
            + "or lower(s.name) like '%' || lower(:q) || '%' or lower(s.city) like '%' || lower(:q) || '%' "
            + "order by case when lower(s.code) = lower(:q) then 0 when lower(s.code) like lower(:q) || '%' then 1 "
            + "when lower(s.name) like lower(:q) || '%' or lower(s.city) like lower(:q) || '%' then 2 else 3 end, "
            + "length(s.name), s.name limit 50", nativeQuery = true)
    List<Station> search(String q);
}
