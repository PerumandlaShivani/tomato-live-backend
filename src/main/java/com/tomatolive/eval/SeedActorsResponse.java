package com.tomatolive.eval;

import java.util.List;

public record SeedActorsResponse(
        List<SeededRiderDto> riders,
        List<SeededActorDto> restaurants,
        List<SeededActorDto> customers
) {
}
