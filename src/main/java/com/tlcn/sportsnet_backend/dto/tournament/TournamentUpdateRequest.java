package com.tlcn.sportsnet_backend.dto.tournament;

import lombok.*;
import lombok.experimental.FieldDefaults;

@Builder
@Data
@NoArgsConstructor
@AllArgsConstructor
@FieldDefaults(level = AccessLevel.PRIVATE)
public class TournamentUpdateRequest {
    String name;
    String description;
    String location;
    String facilityId;
    String bannerUrl;
    String logoUrl;
    String rules;
}
