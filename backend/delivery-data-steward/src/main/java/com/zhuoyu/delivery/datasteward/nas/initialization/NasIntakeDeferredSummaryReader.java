package com.zhuoyu.delivery.datasteward.nas.initialization;

import com.zhuoyu.delivery.shared.contract.nas.NasInitializationCapacityDetail;
import com.zhuoyu.delivery.shared.contract.nas.NasInitializationDeferred;
import com.zhuoyu.delivery.shared.contract.nas.NasInitializationDeferredReason;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

@Component
final class NasIntakeDeferredSummaryReader {
    static final String CAPACITY_KEY = "delivery.storage.nas-intake.content.max-file-bytes";
    static final int BATCH_SIZE = 50;
    private static final String SUMMARY_SQL = """
        SELECT /*+ MAX_EXECUTION_TIME(1500) */ entry.run_handle,
          CASE WHEN entry.failure_code='STORAGE_CONTENT_SCAN_COVERAGE_EXCEEDED' THEN 'CAPACITY_LIMIT'
               WHEN entry.failure_code='NAS_INTAKE_LARGE_FILE_BUSY' THEN 'LARGE_FILE_BUSY'
               WHEN entry.failure_code IN ('STORAGE_CONTENT_SOURCE_CHANGED','STORAGE_CONTENT_SOURCE_NOT_READY','STORAGE_SOURCE_NOT_STABLE')
                 THEN 'SOURCE_NOT_STABLE' ELSE 'RETRY_PENDING' END AS reason_code,
          COUNT(*) AS deferred_files,MIN(entry.retry_after) AS next_retry_at,MAX(entry.size_bytes) AS largest_file_bytes
        FROM data_nas_intake_inventory inventory
        JOIN data_nas_intake_entries entry ON entry.run_handle=inventory.run_handle AND entry.scan_epoch=inventory.scan_epoch
        WHERE inventory.run_handle IN (:handles) AND entry.publication_state='WAITING'
          AND entry.entry_kind='FILE' AND entry.exclusion_reason IS NULL
        GROUP BY entry.run_handle,reason_code ORDER BY entry.run_handle,reason_code
        """;
    private final NamedParameterJdbcTemplate jdbc;
    private final long maxFileBytes;

    NasIntakeDeferredSummaryReader(NamedParameterJdbcTemplate jdbc,
        @Value("${delivery.storage.nas-intake.content.max-file-bytes:34359738368}") long maxFileBytes) {
        this.jdbc=jdbc;
        this.maxFileBytes=maxFileBytes;
    }

    Map<String,NasInitializationDeferred> read(List<String> handles) {
        if(handles.isEmpty()) return Map.of();
        if(handles.size()>BATCH_SIZE || handles.stream().distinct().count()!=handles.size())
            throw new IllegalArgumentException("deferred summary batch must contain at most 50 unique runs");
        List<Group> rows;
        try {
            rows=jdbc.execute(SUMMARY_SQL,new MapSqlParameterSource("handles",handles),statement -> {
                statement.setQueryTimeout(2);
                statement.setMaxRows(BATCH_SIZE*4+1);
                var result=new ArrayList<Group>();
                try(var rs=statement.executeQuery()) {
                    while(rs.next()) {
                        var retry=rs.getTimestamp("next_retry_at");
                        result.add(new Group(rs.getString("run_handle"),rs.getString("reason_code"),
                            rs.getLong("deferred_files"),retry==null?null:retry.toInstant(),rs.getLong("largest_file_bytes")));
                    }
                }
                return result;
            });
        } catch(QueryTimeoutException timeout) {
            return handles.stream().collect(java.util.stream.Collectors.toUnmodifiableMap(
                java.util.function.Function.identity(),ignored -> NasInitializationDeferred.unavailable()));
        }
        if(rows==null || rows.size()>handles.size()*4) throw new IllegalStateException("invalid deferred summary result");
        var grouped=new LinkedHashMap<String,List<Group>>();
        handles.forEach(handle -> grouped.put(handle,new ArrayList<>()));
        for(var row:rows) {
            if(!grouped.containsKey(row.handle()) || row.files()<1) throw new IllegalStateException("invalid deferred summary scope");
            grouped.get(row.handle()).add(row);
        }
        var summaries=new LinkedHashMap<String,NasInitializationDeferred>();
        grouped.forEach((handle,groups) -> {
            long count=0;
            Instant next=null;
            NasInitializationCapacityDetail capacity=null;
            var reasons=new ArrayList<NasInitializationDeferredReason>();
            for(var group:groups) {
                count=Math.addExact(count,group.files());
                if(group.retry()!=null && (next==null || group.retry().isBefore(next))) next=group.retry();
                reasons.add(new NasInitializationDeferredReason(group.reason(),group.files(),group.retry()));
                if("CAPACITY_LIMIT".equals(group.reason()))
                    capacity=new NasInitializationCapacityDetail(CAPACITY_KEY,maxFileBytes,group.largestFile());
            }
            summaries.put(handle,new NasInitializationDeferred(true,count,reasons,next,capacity));
        });
        return Map.copyOf(summaries);
    }

    private record Group(String handle,String reason,long files,Instant retry,long largestFile) {}
}
