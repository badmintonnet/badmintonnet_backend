package com.tlcn.sportsnet_backend.entity;

import com.tlcn.sportsnet_backend.enums.MediaTypeEnum;
import jakarta.persistence.*;
import lombok.*;
import lombok.experimental.FieldDefaults;

@Entity
@Table(name = "club_media")
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
@FieldDefaults(level = AccessLevel.PRIVATE)
public class ClubMedia {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    String id;

    String filename;

    // IMAGE hoặc VIDEO
    @Enumerated(EnumType.STRING)
    MediaTypeEnum type;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "club_id", nullable = false)
    Club club;
}
