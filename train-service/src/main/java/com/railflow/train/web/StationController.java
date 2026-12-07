package com.railflow.train.web;

import com.railflow.common.web.ApiException;
import com.railflow.train.domain.Station;
import com.railflow.train.dto.TrainDtos.CreateStationRequest;
import com.railflow.train.dto.TrainDtos.StationDto;
import com.railflow.train.repository.StationRepository;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@Tag(name = "Stations")
@RestController
@RequestMapping("/api/stations")
@RequiredArgsConstructor
public class StationController {

    private final StationRepository stations;

    @GetMapping
    public List<StationDto> search(@RequestParam(defaultValue = "") String q) {
        List<Station> result = q.isBlank() ? stations.findAll() : stations.search(q.trim());
        return result.stream().limit(50).map(s -> new StationDto(s.getId(), s.getCode(), s.getName(), s.getCity())).toList();
    }

    @PreAuthorize("hasRole('ADMIN')")
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public StationDto create(@Valid @RequestBody CreateStationRequest req) {
        if (stations.findByCode(req.code().toUpperCase()).isPresent()) {
            throw ApiException.conflict("STATION_EXISTS", "Station code already exists");
        }
        Station s = new Station();
        s.setCode(req.code().toUpperCase());
        s.setName(req.name());
        s.setCity(req.city());
        s = stations.save(s);
        return new StationDto(s.getId(), s.getCode(), s.getName(), s.getCity());
    }
}
