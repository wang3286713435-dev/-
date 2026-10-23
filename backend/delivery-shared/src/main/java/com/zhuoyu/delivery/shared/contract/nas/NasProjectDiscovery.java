package com.zhuoyu.delivery.shared.contract.nas;

import java.time.Instant;
import java.util.List;

public record NasProjectDiscovery(String scanHandle, Instant observedAt, int excludedEntries, List<Candidate> projects) {
    public NasProjectDiscovery { projects = List.copyOf(projects); }
    public record Candidate(String candidateHandle, String name, boolean identityAvailable) {}
}
