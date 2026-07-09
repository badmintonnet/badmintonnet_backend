package com.tlcn.sportsnet_backend.dto.club;

import com.tlcn.sportsnet_backend.enums.ClubVisibilityEnum;
import lombok.*;
import lombok.experimental.FieldDefaults;

import java.util.List;
import java.util.Set;

@Builder
@Data
@NoArgsConstructor
@AllArgsConstructor
@FieldDefaults(level = AccessLevel.PRIVATE)
public class ClubCreateRequest {
    String name;
    String description;
    String rules;
    String logoUrl;
    String location;
    String facilityId;
    int maxMembers;
    double minLevel;
    double maxLevel;
    ClubVisibilityEnum visibility;
    Set<String> tags;
    // Tên các file media (ảnh/video) đã upload sẵn muốn giữ lại (chỉ dùng khi update)
    List<String> keepFileNames;
    // Tên các file media (ảnh/video) mới upload cần thêm vào CLB
    List<String> newFileNames;
}
