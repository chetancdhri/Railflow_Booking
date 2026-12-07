package com.railflow.train.repository;

import com.railflow.train.domain.RouteStop;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface RouteStopRepository extends JpaRepository<RouteStop, Long> {

    /** Pairs of (boarding stop, alighting stop) for every active train that serves from -> to in that direction. */
    @Query("select s1, s2 from RouteStop s1 join RouteStop s2 on s1.train = s2.train "
            + "join fetch s1.train t "
            + "where s1.station.code = :from and s2.station.code = :to "
            + "and s1.stopSequence < s2.stopSequence and t.active = true")
    List<Object[]> findConnections(String from, String to);
}
