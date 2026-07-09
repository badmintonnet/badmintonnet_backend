package com.tlcn.sportsnet_backend.dto.club;

import com.tlcn.sportsnet_backend.enums.MediaTypeEnum;
import lombok.*;
import lombok.experimental.FieldDefaults;

@Builder
@Data
@NoArgsConstructor
@AllArgsConstructor
@FieldDefaults(level = AccessLevel.PRIVATE)
public class ClubMediaResponse {
    String fileName;
    String url;
    MediaTypeEnum type;
}
