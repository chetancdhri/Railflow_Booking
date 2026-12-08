package com.railflow.train.web;

import com.railflow.common.web.ApiException;
import com.railflow.train.domain.Station;
import com.railflow.train.dto.TrainDtos.CreateStationRequest;
import com.railflow.train.dto.TrainDtos.StationDto;
import com.railflow.train.railcore.StationLookupService;
import com.railflow.train.repository.StationRepository;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@Tag(name = "Stations")
@RestController
@RequestMapping("/api/stations")
@RequiredArgsConstructor
public class StationController {

    private final StationRepository stations;
    private final StationLookupService lookup;

    @GetMapping
    public List<StationDto> search(@RequestParam(defaultValue = "") String q) {
        // LIKE wildcards in user input would turn "%" into "match everything"; strip them.
        String query = q.replaceAll("[%_\\\\]", "").trim();
        if (query.length() > 50) {
            query = query.substring(0, 50);
        }
        // The table grows with every RailCore lookup: an empty query must not load all of it.
        List<Station> result = query.isEmpty()
                ? stations.findAll(PageRequest.of(0, 50, Sort.by("name"))).getContent()
                : stations.search(query);
        // Only signed-in users can spend upstream quota: autocomplete is a public endpoint.
        if (!query.isEmpty() && signedIn() && lookup.shouldLookUp(query, result.size()) && lookup.lookUp(query) > 0) {
            result = stations.search(query);
        }
        return result.stream().map(s -> new StationDto(s.getId(), s.getCode(), s.getName(), s.getCity())).toList();
    }

    private static boolean signedIn() {
        var auth = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.isAuthenticated()
                && !(auth instanceof org.springframework.security.authentication.AnonymousAuthenticationToken);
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
