package com.zhuoyu.delivery.integration.collaboration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.datasteward.thumbnail.AuthoritativeFileThumbnailResolver;
import com.zhuoyu.delivery.datasteward.thumbnail.FileThumbnailTarget;
import com.zhuoyu.delivery.shared.contract.file.FileThumbnailSource;
import com.zhuoyu.delivery.shared.contract.file.UnifiedFileDtos;
import com.zhuoyu.delivery.shared.contract.file.FileDirectoryIdentityMode;
import com.zhuoyu.delivery.shared.contract.file.FileSearchScope;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

@SuppressWarnings({"rawtypes", "unchecked"})
class DataHubUnifiedFileQueryGatewayAdapterReadyTest {

    private static final Long PROJECT_ID = 503L;
    private static final String NAMESPACE = "0123456789abcdef0123456789abcdef";
    private static final String ASSET_UUID = "6f0d5363-5487-4dd7-bf95-6d0700d78bc4";

    @Test
    void unifiedGatewayReadsOneReadOnlyTransactionalSnapshot() {
        Transactional transactional = DataHubUnifiedFileQueryGatewayAdapter.class
            .getAnnotation(Transactional.class);

        assertThat(transactional).isNotNull();
        assertThat(transactional.readOnly()).isTrue();
    }

    @Test
    void readyRootLoadsOnlyTheRootLayerWithoutLegacyProjectScan() throws Exception {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        List<String> sqlSeen = new ArrayList<>();
        when(jdbc.query(
            anyString(),
            any(MapSqlParameterSource.class),
            any(RowMapper.class)
        )).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            sqlSeen.add(sql);
            RowMapper<Object> mapper = invocation.getArgument(2);
            if (sql.contains("data_project_storage_workspaces workspace")) {
                return List.of(mapper.mapRow(workspaceRow("READY"), 0));
            }
            if (sql.contains("FROM data_nas_directory_records d")) {
                if (sql.contains("d.id = :directoryId")) {
                    return List.of(mapper.mapRow(directoryRow(11L, null, "", "P-503", true), 0));
                }
                if (sql.contains("d.parent_id = :parentId")) {
                    return List.of(mapper.mapRow(
                        directoryRow(12L, 11L, "design", "设计资料", false),
                        0
                    ));
                }
                return List.of(
                    mapper.mapRow(directoryRow(11L, null, "", "P-503", true), 0),
                    mapper.mapRow(directoryRow(12L, 11L, "design", "设计资料", false), 1)
                );
            }
            return List.of();
        });
        when(jdbc.queryForList(anyString(), any(MapSqlParameterSource.class), any(Class.class)))
            .thenAnswer(invocation -> {
                String sql = invocation.getArgument(0);
                sqlSeen.add(sql);
                return sql.contains("FROM data_asset_project_path_mappings mapping")
                    ? List.of("/nas/P-503")
                    : List.of();
            });
        when(jdbc.queryForObject(
            anyString(),
            any(MapSqlParameterSource.class),
            any(Class.class)
        )).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            sqlSeen.add(sql);
            if (sql.contains("SELECT NOT EXISTS")) {
                return Boolean.TRUE;
            }
            if (sql.contains("FROM data_nas_directory_records")) {
                return 1L;
            }
            return 0L;
        });

        UnifiedFileDtos.BrowserPage page = new DataHubUnifiedFileQueryGatewayAdapter(
            jdbc,
            new UnifiedFileOpaqueCodec()
        ).root(PROJECT_ID, 20, null);

        assertThat(page.items()).extracting(UnifiedFileDtos.BrowserEntry::name)
            .containsExactly("设计资料");
        assertThat(sqlSeen).noneMatch(sql -> sql.contains("SELECT DISTINCT f.logical_path"));
        assertThat(sqlSeen).noneMatch(sql -> sql.contains("FROM data_asset_project_path_mappings mapping"));
        assertThat(sqlSeen).as("READY reads must trust the O(1) workspace sentinel")
            .noneMatch(sql -> sql.contains("SELECT NOT EXISTS")
                || sql.contains("LEFT JOIN data_nas_directory_records bound_directory"));
        assertThat(sqlSeen.stream()
            .filter(sql -> sql.contains("FROM data_nas_directory_records d"))
            .toList())
            .allSatisfy(sql -> assertThat(sql)
                .containsAnyOf(
                    "d.id = :directoryId",
                    "d.parent_id = :parentId",
                    "d.id IN (:directoryIds)"
                ));
        assertThat(sqlSeen.stream()
            .filter(sql -> sql.contains("ORDER BY f.original_name ASC"))
            .toList())
            .singleElement()
            .satisfies(sql -> assertThat(sql)
                .contains("version.file_id = f.id")
                .contains("artifact.file_id = f.id")
                .contains("integration.model_file_id = f.id")
                .doesNotContain("GROUP BY version.file_id")
                .doesNotContain("GROUP BY file_id")
                .doesNotContain("GROUP BY model_file_id"));
    }

    @Test
    void readyRootPagesDirectoriesInSqlAndKeepsHasChildren() throws Exception {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        UnifiedFileOpaqueCodec codec = new UnifiedFileOpaqueCodec();
        List<String> sqlSeen = new ArrayList<>();
        when(jdbc.query(
            anyString(),
            any(MapSqlParameterSource.class),
            any(RowMapper.class)
        )).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            sqlSeen.add(sql);
            RowMapper<Object> mapper = invocation.getArgument(2);
            if (sql.contains("data_project_storage_workspaces workspace")) {
                return List.of(mapper.mapRow(workspaceRow("READY"), 0));
            }
            if (sql.contains("d.id = :directoryId")) {
                return List.of(mapper.mapRow(directoryRow(11L, null, "", "P-503", true), 0));
            }
            if (sql.startsWith("WITH RECURSIVE directory_ancestors AS")) {
                return List.of(mapper.mapRow(
                    directoryRow(11L, null, "", "P-503", true),
                    0
                ));
            }
            if (sql.contains("d.parent_id = :parentId")) {
                return List.of(
                    mapper.mapRow(
                        directoryRow(
                            12L,
                            11L,
                            "architecture",
                            "建筑",
                            false,
                            "STORED_ID",
                            true
                        ),
                        0
                    ),
                    mapper.mapRow(
                        directoryRow(
                            13L,
                            11L,
                            "structure",
                            "结构",
                            false,
                            "STORED_ID",
                            false
                        ),
                        1
                    )
                );
            }
            return List.of();
        });
        when(jdbc.queryForObject(
            anyString(),
            any(MapSqlParameterSource.class),
            any(Class.class)
        )).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            sqlSeen.add(sql);
            if (sql.contains("SELECT NOT EXISTS")) {
                return Boolean.TRUE;
            }
            if (sql.contains("FROM data_nas_directory_records")) {
                return 2L;
            }
            return 0L;
        });

        UnifiedFileDtos.BrowserPage page = new DataHubUnifiedFileQueryGatewayAdapter(
            jdbc,
            codec
        ).root(PROJECT_ID, 1, null);

        assertThat(page.total()).isEqualTo(2L);
        assertThat(page.items()).singleElement().satisfies(item -> {
            assertThat(item.name()).isEqualTo("建筑");
            assertThat(item.hasChildren()).isTrue();
        });
        assertThat(page.hasMore()).isTrue();
        assertThat(page.nextCursor()).startsWith("ufc_");
        assertThat(codec.keysetState(
            NAMESPACE,
            "projection:7:entries:"
                + codec.directoryHandle(
                    NAMESPACE,
                    11L,
                    FileDirectoryIdentityMode.LEGACY_HYBRID
                )
                + ":1",
            page.nextCursor()
        )).isEqualTo("K2|D|12");
        assertThat(sqlSeen.stream()
            .filter(sql -> sql.contains("d.parent_id = :parentId")
                && sql.contains("ORDER BY d.display_name"))
            .toList())
            .singleElement()
            .satisfies(sql -> assertThat(sql)
                .contains("d.id > :afterDirectoryId")
                .contains("LIMIT :directoryLimit")
                .doesNotContain("LOWER(d.display_name) >")
                .doesNotContain(" OFFSET "));
    }

    @Test
    void readyRootUsesAFileKeysetCursorWithoutOffsetForADeepPage() throws Exception {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        UnifiedFileOpaqueCodec codec = new UnifiedFileOpaqueCodec();
        String rootHandle = codec.directoryHandle(
            NAMESPACE,
            11L,
            FileDirectoryIdentityMode.LEGACY_HYBRID
        );
        String previousName = "model-099899.rvt";
        String cursor = codec.keysetCursor(
            NAMESPACE,
            "projection:7:entries:" + rootHandle + ":100",
            "K1|F|" + base64(previousName) + "|99899"
        );
        List<String> sqlSeen = new ArrayList<>();
        when(jdbc.query(
            anyString(),
            any(MapSqlParameterSource.class),
            any(RowMapper.class)
        )).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            MapSqlParameterSource parameters = invocation.getArgument(1);
            RowMapper<Object> mapper = invocation.getArgument(2);
            sqlSeen.add(sql);
            if (sql.contains("data_project_storage_workspaces workspace")) {
                return List.of(mapper.mapRow(workspaceRow("READY"), 0));
            }
            if (sql.contains("d.id = :directoryId")) {
                return List.of(mapper.mapRow(
                    directoryRow(11L, null, "", "P-503", true),
                    0
                ));
            }
            if (sql.contains("f.id = :rowId")) {
                return List.of(mapper.mapRow(fileRow(
                    99899L,
                    11L,
                    previousName,
                    null
                ), 0));
            }
            if (sql.contains("ORDER BY f.original_name ASC")) {
                assertThat(parameters.getValue("afterFileName")).isEqualTo(previousName);
                assertThat(parameters.getValue("afterFileId")).isEqualTo(99899L);
                return List.of(mapper.mapRow(fileRow(
                    99900L,
                    11L,
                    "model-099900.rvt",
                    null
                ), 0));
            }
            if (sql.contains("d.id IN (:directoryIds)")) {
                return List.of(mapper.mapRow(
                    directoryRow(11L, null, "", "P-503", true),
                    0
                ));
            }
            return List.of();
        });
        when(jdbc.queryForObject(
            anyString(),
            any(MapSqlParameterSource.class),
            any(Class.class)
        )).thenAnswer(invocation -> invocation.<String>getArgument(0)
            .contains("FROM data_file_resources") ? 100_000L : 0L);

        UnifiedFileDtos.BrowserPage page = new DataHubUnifiedFileQueryGatewayAdapter(
            jdbc,
            codec
        ).root(PROJECT_ID, 100, cursor);

        assertThat(page.items()).extracting(UnifiedFileDtos.BrowserEntry::name)
            .containsExactly("model-099900.rvt");
        assertThat(sqlSeen.stream()
            .filter(sql -> sql.contains("ORDER BY f.original_name ASC"))
            .toList())
            .singleElement()
            .satisfies(sql -> assertThat(sql)
                .contains("f.original_name > :afterFileName")
                .contains("f.id > :afterFileId")
                .doesNotContain(" OFFSET "));
    }

    @Test
    void readyRootRejectsACursorIssuedByTheFallbackReader() throws Exception {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        UnifiedFileOpaqueCodec codec = new UnifiedFileOpaqueCodec();
        String rootHandle = codec.directoryHandle(
            NAMESPACE,
            11L,
            FileDirectoryIdentityMode.LEGACY_HYBRID
        );
        String fallbackCursor = codec.cursor(
            NAMESPACE,
            "entries:" + rootHandle + ":1",
            1
        );
        when(jdbc.query(
            anyString(),
            any(MapSqlParameterSource.class),
            any(RowMapper.class)
        )).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            RowMapper<Object> mapper = invocation.getArgument(2);
            if (sql.contains("data_project_storage_workspaces workspace")) {
                return List.of(mapper.mapRow(workspaceRow("READY", 4L), 0));
            }
            if (sql.contains("d.id = :directoryId")) {
                return List.of(mapper.mapRow(
                    directoryRow(11L, null, "", "P-503", true),
                    0
                ));
            }
            return List.of();
        });
        when(jdbc.queryForObject(
            anyString(),
            any(MapSqlParameterSource.class),
            any(Class.class)
        )).thenReturn(1L);

        DataHubUnifiedFileQueryGatewayAdapter adapter =
            new DataHubUnifiedFileQueryGatewayAdapter(jdbc, codec);

        assertThatThrownBy(() -> adapter.root(PROJECT_ID, 1, fallbackCursor))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("FILE_ACCESS_CONTEXT_INVALID");
    }

    @Test
    void readyRootFailsClosedWhenAPersistedDirectoryDigestIsMalformed() throws Exception {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.query(
            anyString(),
            any(MapSqlParameterSource.class),
            any(RowMapper.class)
        )).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            RowMapper<Object> mapper = invocation.getArgument(2);
            if (sql.contains("data_project_storage_workspaces workspace")) {
                return List.of(mapper.mapRow(workspaceRow("READY"), 0));
            }
            if (sql.contains("d.id = :directoryId")) {
                return List.of(mapper.mapRow(directoryRow(
                    11L,
                    null,
                    "",
                    "P-503",
                    true,
                    "STORED_ID",
                    false,
                    "not-a-sha256"
                ), 0));
            }
            return List.of();
        });

        DataHubUnifiedFileQueryGatewayAdapter adapter =
            new DataHubUnifiedFileQueryGatewayAdapter(jdbc, new UnifiedFileOpaqueCodec());

        assertThatThrownBy(() -> adapter.root(PROJECT_ID, 20, null))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLAB_RESOURCE_NOT_FOUND");
    }

    @Test
    void readyEntriesResolveLegacyPathHandleByIndexedDigestAndLoadOnlyAncestors() throws Exception {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        UnifiedFileOpaqueCodec codec = new UnifiedFileOpaqueCodec();
        String directoryHandle = codec.legacyPathDirectoryHandle(NAMESPACE, "design");
        String childHandle = codec.directoryHandle(
            NAMESPACE,
            13L,
            FileDirectoryIdentityMode.LEGACY_HYBRID
        );
        List<String> sqlSeen = new ArrayList<>();
        when(jdbc.query(
            anyString(),
            any(MapSqlParameterSource.class),
            any(RowMapper.class)
        )).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            MapSqlParameterSource parameters = invocation.getArgument(1);
            RowMapper<Object> mapper = invocation.getArgument(2);
            sqlSeen.add(sql);
            if (sql.contains("data_project_storage_workspaces workspace")) {
                return List.of(mapper.mapRow(workspaceRow("READY"), 0));
            }
            if (sql.contains("d.legacy_alias_digest = :directoryDigest")) {
                assertThat(parameters.getValue("projectId")).isEqualTo(PROJECT_ID);
                assertThat(parameters.getValue("directoryDigest"))
                    .isEqualTo(codec.directoryDigest(
                        directoryHandle,
                        FileDirectoryIdentityMode.LEGACY_HYBRID
                    ));
                return List.of(mapper.mapRow(directoryRow(
                    12L,
                    11L,
                    "design",
                    "设计资料",
                    false,
                    "LEGACY_PATH",
                    true
                ), 0));
            }
            if (sql.contains("d.id = :directoryId")) {
                return List.of(mapper.mapRow(
                    directoryRow(11L, null, "", "P-503", true),
                    0
                ));
            }
            if (sql.contains("d.parent_id = :parentId")) {
                return List.of(mapper.mapRow(directoryRow(
                    13L,
                    12L,
                    "design/drawings",
                    "图纸",
                    false,
                    "STORED_ID",
                    false
                ), 0));
            }
            if (sql.contains("FROM data_nas_directory_records d")) {
                return List.of(
                    mapper.mapRow(directoryRow(11L, null, "", "P-503", true), 0),
                    mapper.mapRow(directoryRow(
                        12L,
                        11L,
                        "design",
                        "设计资料",
                        false,
                        "LEGACY_PATH",
                        true
                    ), 1),
                    mapper.mapRow(directoryRow(
                        13L,
                        12L,
                        "design/drawings",
                        "图纸",
                        false
                    ), 2)
                );
            }
            return List.of();
        });
        when(jdbc.queryForList(anyString(), any(MapSqlParameterSource.class), any(Class.class)))
            .thenAnswer(invocation -> {
                String sql = invocation.getArgument(0);
                sqlSeen.add(sql);
                return sql.contains("FROM data_asset_project_path_mappings mapping")
                    ? List.of("/nas/P-503")
                    : List.of();
            });
        when(jdbc.queryForObject(
            anyString(),
            any(MapSqlParameterSource.class),
            any(Class.class)
        )).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            sqlSeen.add(sql);
            if (sql.contains("SELECT NOT EXISTS")) {
                return Boolean.TRUE;
            }
            if (sql.contains("FROM data_nas_directory_records")) {
                return 1L;
            }
            return 0L;
        });

        UnifiedFileDtos.BrowserPage page = new DataHubUnifiedFileQueryGatewayAdapter(jdbc, codec)
            .entries(PROJECT_ID, directoryHandle, 20, null);

        assertThat(page.directoryId()).isEqualTo(directoryHandle);
        assertThat(page.currentDirectoryAccess()).satisfies(access -> {
            assertThat(access.projectId()).isEqualTo(PROJECT_ID.toString());
            assertThat(access.resourceType()).isEqualTo("DIRECTORY");
            assertThat(access.identity().directoryId()).isEqualTo(directoryHandle);
            assertThat(access.rowVersion()).isEqualTo(7L);
        });
        assertThat(page.breadcrumbs()).extracting(UnifiedFileDtos.Breadcrumb::name)
            .containsExactly("P-503", "设计资料");
        assertThat(page.items()).singleElement().satisfies(item -> {
            assertThat(item.name()).isEqualTo("图纸");
            assertThat(item.access().identity().directoryId()).isEqualTo(childHandle);
        });
        assertThat(sqlSeen).anySatisfy(sql -> assertThat(sql)
            .contains("d.project_id = :projectId")
            .contains("d.directory_identity_digest = :directoryDigest")
            .doesNotContain("SHA2("));
        assertThat(sqlSeen).noneMatch(sql -> sql.contains("SELECT DISTINCT f.logical_path"));
        assertThat(sqlSeen).noneMatch(sql -> sql.contains("FROM data_asset_project_path_mappings mapping"));
        assertThat(sqlSeen).noneMatch(sql -> sql.contains(
            "ORDER BY d.root_node DESC, d.relative_path ASC"
        ));
    }

    @Test
    void readyEntriesRejectACrossProjectDirectoryHandleWithoutScanningTheProject() throws Exception {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        UnifiedFileOpaqueCodec codec = new UnifiedFileOpaqueCodec();
        String foreignHandle = codec.legacyPathDirectoryHandle(
            "fedcba9876543210fedcba9876543210",
            "design"
        );
        List<String> sqlSeen = new ArrayList<>();
        when(jdbc.query(
            anyString(),
            any(MapSqlParameterSource.class),
            any(RowMapper.class)
        )).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            sqlSeen.add(sql);
            RowMapper<Object> mapper = invocation.getArgument(2);
            if (sql.contains("data_project_storage_workspaces workspace")) {
                return List.of(mapper.mapRow(workspaceRow("READY"), 0));
            }
            return List.of();
        });
        when(jdbc.queryForObject(
            anyString(),
            any(MapSqlParameterSource.class),
            any(Class.class)
        )).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            sqlSeen.add(sql);
            return sql.contains("SELECT NOT EXISTS") ? Boolean.TRUE : 0L;
        });

        DataHubUnifiedFileQueryGatewayAdapter adapter =
            new DataHubUnifiedFileQueryGatewayAdapter(jdbc, codec);

        assertThatThrownBy(() -> adapter.entries(PROJECT_ID, foreignHandle, 20, null))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLAB_RESOURCE_NOT_FOUND");
        assertThat(sqlSeen).anySatisfy(sql -> assertThat(sql)
            .contains("d.project_id = :projectId")
            .contains("d.directory_identity_digest = :directoryDigest"));
        assertThat(sqlSeen).noneMatch(sql -> sql.contains(
            "ORDER BY d.root_node DESC, d.relative_path ASC"
        ));
        assertThat(sqlSeen).noneMatch(sql -> sql.contains("SELECT DISTINCT f.logical_path"));
        assertThat(sqlSeen).noneMatch(sql -> sql.contains("FROM data_asset_project_path_mappings mapping"));
    }

    @Test
    void staleWorkspaceFallsBackWithoutAProjectWideCompletenessProbe() throws Exception {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        List<String> sqlSeen = new ArrayList<>();
        when(jdbc.query(
            anyString(),
            any(MapSqlParameterSource.class),
            any(RowMapper.class)
        )).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            RowMapper<Object> mapper = invocation.getArgument(2);
            sqlSeen.add(sql);
            if (sql.contains("data_project_storage_workspaces workspace")) {
                return List.of(mapper.mapRow(workspaceRow("STALE"), 0));
            }
            if (sql.contains("FROM data_nas_directory_records d")) {
                return List.of(mapper.mapRow(
                    directoryRow(11L, null, "", "P-503", true),
                    0
                ));
            }
            return List.of();
        });
        when(jdbc.queryForList(anyString(), any(MapSqlParameterSource.class), any(Class.class)))
            .thenAnswer(invocation -> {
                sqlSeen.add(invocation.getArgument(0));
                return List.of();
            });
        when(jdbc.queryForObject(
            anyString(),
            any(MapSqlParameterSource.class),
            any(Class.class)
        )).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            sqlSeen.add(sql);
            return 0L;
        });

        UnifiedFileDtos.BrowserPage page = new DataHubUnifiedFileQueryGatewayAdapter(
            jdbc,
            new UnifiedFileOpaqueCodec()
        ).root(PROJECT_ID, 20, null);

        assertThat(page.items()).isEmpty();
        assertThat(sqlSeen).noneMatch(sql -> sql.contains("SELECT NOT EXISTS")
            || sql.contains("LEFT JOIN data_nas_directory_records bound_directory"));
        assertThat(sqlSeen).anyMatch(sql -> sql.contains(
            "ORDER BY d.root_node DESC, d.relative_path ASC"
        ));
    }

    @Test
    void runningWorkspaceFallsBackWithoutAProjectWideCompletenessProbe() throws Exception {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        List<String> sqlSeen = new ArrayList<>();
        when(jdbc.query(
            anyString(),
            any(MapSqlParameterSource.class),
            any(RowMapper.class)
        )).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            RowMapper<Object> mapper = invocation.getArgument(2);
            sqlSeen.add(sql);
            if (sql.contains("data_project_storage_workspaces workspace")) {
                return List.of(mapper.mapRow(workspaceRow("RUNNING"), 0));
            }
            if (sql.contains("FROM data_nas_directory_records d")) {
                return List.of(mapper.mapRow(
                    directoryRow(11L, null, "", "P-503", true),
                    0
                ));
            }
            return List.of();
        });
        when(jdbc.queryForList(anyString(), any(MapSqlParameterSource.class), any(Class.class)))
            .thenAnswer(invocation -> {
                sqlSeen.add(invocation.getArgument(0));
                return List.of();
            });
        when(jdbc.queryForObject(
            anyString(),
            any(MapSqlParameterSource.class),
            any(Class.class)
        )).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            sqlSeen.add(sql);
            return 0L;
        });

        UnifiedFileDtos.BrowserPage page = new DataHubUnifiedFileQueryGatewayAdapter(
            jdbc,
            new UnifiedFileOpaqueCodec()
        ).root(PROJECT_ID, 20, null);

        assertThat(page.items()).isEmpty();
        assertThat(sqlSeen).noneMatch(sql -> sql.contains("SELECT NOT EXISTS")
            || sql.contains("projection_directory.directory_identity_digest IS NULL"));
        assertThat(sqlSeen).anyMatch(sql -> sql.contains(
            "ORDER BY d.root_node DESC, d.relative_path ASC"
        ));
    }

    @Test
    void readyProjectSearchPagesMatchingDirectoriesAndBatchLoadsTheirAncestors() throws Exception {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        List<String> sqlSeen = new ArrayList<>();
        when(jdbc.query(
            anyString(),
            any(MapSqlParameterSource.class),
            any(RowMapper.class)
        )).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            MapSqlParameterSource parameters = invocation.getArgument(1);
            RowMapper<Object> mapper = invocation.getArgument(2);
            sqlSeen.add(sql);
            if (sql.contains("data_project_storage_workspaces workspace")) {
                return List.of(mapper.mapRow(workspaceRow("READY"), 0));
            }
            if (sql.contains("d.id = :directoryId")) {
                return List.of(mapper.mapRow(
                    directoryRow(11L, null, "", "P-503", true),
                    0
                ));
            }
            if (sql.startsWith("WITH RECURSIVE directory_ancestors AS")) {
                assertThat(parameters.getValue("directoryIds"))
                    .isEqualTo(List.of(11L, 13L));
                return List.of(
                    mapper.mapRow(
                        directoryRow(11L, null, "", "P-503", true),
                        0
                    ),
                    mapper.mapRow(directoryRow(
                        12L,
                        11L,
                        "design",
                        "设计资料",
                        false,
                        "LEGACY_PATH",
                        true
                    ), 1),
                    mapper.mapRow(directoryRow(
                        13L,
                        12L,
                        "design/drawings",
                        "图纸",
                        false,
                        "LEGACY_PATH",
                        false
                    ), 2)
                );
            }
            if (sql.contains("d.display_name LIKE :directorySearchPattern")) {
                return List.of(mapper.mapRow(directoryRow(
                    13L,
                    12L,
                    "design/drawings",
                    "图纸",
                    false,
                    "LEGACY_PATH",
                    false
                ), 0));
            }
            if (sql.contains("FROM data_nas_directory_records d")) {
                return List.of(
                    mapper.mapRow(directoryRow(11L, null, "", "P-503", true), 0),
                    mapper.mapRow(directoryRow(
                        12L,
                        11L,
                        "design",
                        "设计资料",
                        false,
                        "LEGACY_PATH",
                        true
                    ), 1),
                    mapper.mapRow(directoryRow(
                        13L,
                        12L,
                        "design/drawings",
                        "图纸",
                        false,
                        "LEGACY_PATH",
                        false
                    ), 2)
                );
            }
            return List.of();
        });
        when(jdbc.queryForList(anyString(), any(MapSqlParameterSource.class), any(Class.class)))
            .thenAnswer(invocation -> {
                sqlSeen.add(invocation.getArgument(0));
                return List.of();
            });
        when(jdbc.queryForObject(
            anyString(),
            any(MapSqlParameterSource.class),
            any(Class.class)
        )).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            sqlSeen.add(sql);
            if (sql.contains("SELECT NOT EXISTS")) {
                return Boolean.TRUE;
            }
            if (sql.contains("FROM data_nas_directory_records")) {
                return 1L;
            }
            return 0L;
        });

        UnifiedFileDtos.BrowserPage page = new DataHubUnifiedFileQueryGatewayAdapter(
            jdbc,
            new UnifiedFileOpaqueCodec()
        ).search(PROJECT_ID, "图纸", FileSearchScope.PROJECT, null, 20, null);

        assertThat(page.breadcrumbs()).extracting(UnifiedFileDtos.Breadcrumb::name)
            .containsExactly("P-503");
        assertThat(page.items()).singleElement().satisfies(item -> {
            assertThat(item.name()).isEqualTo("图纸");
            assertThat(item.locationLabel()).isEqualTo("P-503 / 设计资料 / 图纸");
        });
        assertThat(sqlSeen).anySatisfy(sql -> assertThat(sql)
            .contains("d.project_id = :projectId")
            .contains("d.root_node = 0")
            .contains("d.display_name LIKE :directorySearchPattern")
            .contains("d.id > :afterDirectoryId")
            .contains("LIMIT :directoryLimit")
            .doesNotContain(" OFFSET "));
        assertThat(sqlSeen).anySatisfy(sql -> assertThat(sql)
            .contains("d.project_id = :projectId")
            .contains("d.id IN (:directoryIds)"));
        assertThat(sqlSeen).noneMatch(sql -> sql.contains(
            "ORDER BY d.root_node DESC, d.relative_path ASC"
        ));
        assertThat(sqlSeen).noneMatch(sql -> sql.contains("SELECT DISTINCT f.logical_path"));
        assertThat(sqlSeen).noneMatch(sql -> sql.contains("FROM data_asset_project_path_mappings mapping"));
    }

    @Test
    void readySubtreeSearchEscapesWildcardCharactersInTheDirectoryPath()
        throws Exception {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        UnifiedFileOpaqueCodec codec = new UnifiedFileOpaqueCodec();
        String relativePath = "design%_!/child";
        String directoryHandle = codec.legacyPathDirectoryHandle(
            NAMESPACE,
            relativePath
        );
        List<String> sqlSeen = new ArrayList<>();
        List<MapSqlParameterSource> parametersSeen = new ArrayList<>();
        when(jdbc.query(
            anyString(),
            any(MapSqlParameterSource.class),
            any(RowMapper.class)
        )).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            MapSqlParameterSource parameters = invocation.getArgument(1);
            RowMapper<Object> mapper = invocation.getArgument(2);
            sqlSeen.add(sql);
            parametersSeen.add(parameters);
            if (sql.contains("data_project_storage_workspaces workspace")) {
                return List.of(mapper.mapRow(workspaceRow("READY"), 0));
            }
            if (sql.contains("d.directory_identity_digest = :directoryDigest")) {
                return List.of(mapper.mapRow(directoryRow(
                    12L,
                    11L,
                    relativePath,
                    "特殊目录",
                    false,
                    "LEGACY_PATH",
                    false
                ), 0));
            }
            if (sql.startsWith("WITH RECURSIVE directory_ancestors AS")) {
                return List.of(
                    mapper.mapRow(directoryRow(
                        12L,
                        11L,
                        relativePath,
                        "特殊目录",
                        false,
                        "LEGACY_PATH",
                        false
                    ), 0),
                    mapper.mapRow(
                        directoryRow(11L, null, "", "P-503", true),
                        1
                    )
                );
            }
            return List.of();
        });
        when(jdbc.queryForObject(
            anyString(),
            any(MapSqlParameterSource.class),
            any(Class.class)
        )).thenAnswer(invocation -> {
            sqlSeen.add(invocation.getArgument(0));
            parametersSeen.add(invocation.getArgument(1));
            return 0L;
        });

        UnifiedFileDtos.BrowserPage page = new DataHubUnifiedFileQueryGatewayAdapter(
            jdbc,
            codec
        ).search(
            PROJECT_ID,
            "model",
            FileSearchScope.DESCENDANTS,
            directoryHandle,
            20,
            null
        );

        assertThat(page.items()).isEmpty();
        assertThat(parametersSeen.stream()
            .filter(parameters -> parameters.hasValue("directoryPathDescendants"))
            .toList())
            .isNotEmpty()
            .allSatisfy(parameters -> assertThat(
                parameters.getValue("directoryPathDescendants")
            ).isEqualTo("design!%!_!!/child/%"));
        assertThat(sqlSeen).anySatisfy(sql -> assertThat(sql)
            .contains("BINARY d.relative_path LIKE BINARY :directoryPathDescendants ESCAPE '!'")
            .doesNotContain("LIKE CONCAT(:directoryPath, '/%')"));
        assertThat(sqlSeen).anySatisfy(sql -> assertThat(sql)
            .contains("LIKE BINARY :directoryPathDescendants ESCAPE '!'")
            .doesNotContain("LIKE CONCAT(:directoryPath, '/%')"));
    }

    @Test
    void readySearchFailsClosedWhenTheDirectoryBatchDoesNotMatchRequestedIds()
        throws Exception {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.query(
            anyString(),
            any(MapSqlParameterSource.class),
            any(RowMapper.class)
        )).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            RowMapper<Object> mapper = invocation.getArgument(2);
            if (sql.contains("data_project_storage_workspaces workspace")) {
                return List.of(mapper.mapRow(workspaceRow("READY"), 0));
            }
            if (sql.contains("d.id = :directoryId")) {
                return List.of(mapper.mapRow(
                    directoryRow(11L, null, "", "P-503", true),
                    0
                ));
            }
            if (sql.contains("ORDER BY f.original_name ASC")) {
                return List.of(mapper.mapRow(fileRow(13L, "design/model.rvt"), 0));
            }
            if (sql.contains("d.id IN (:directoryIds)")) {
                return List.of(mapper.mapRow(directoryRow(
                    12L,
                    11L,
                    "design",
                    "设计资料",
                    false,
                    "LEGACY_PATH",
                    false
                ), 0));
            }
            return List.of();
        });
        when(jdbc.queryForObject(
            anyString(),
            any(MapSqlParameterSource.class),
            any(Class.class)
        )).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            return sql.contains("FROM data_nas_directory_records") ? 0L : 1L;
        });

        DataHubUnifiedFileQueryGatewayAdapter adapter =
            new DataHubUnifiedFileQueryGatewayAdapter(jdbc, new UnifiedFileOpaqueCodec());

        assertThatThrownBy(() -> adapter.search(
            PROJECT_ID,
            "model",
            FileSearchScope.PROJECT,
            null,
            20,
            null
        )).isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLAB_RESOURCE_NOT_FOUND");
    }

    @Test
    void readySearchCursorContinuesFromDirectoriesIntoFilesWithoutLeakingNasPaths()
        throws Exception {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        UnifiedFileOpaqueCodec codec = new UnifiedFileOpaqueCodec();
        String rootHandle = codec.directoryHandle(
            NAMESPACE,
            11L,
            FileDirectoryIdentityMode.LEGACY_HYBRID
        );
        String cursor = codec.keysetCursor(
            NAMESPACE,
            "projection:7:search:PROJECT:" + rootHandle + ":model:1",
            "K1|F||0"
        );
        List<String> sqlSeen = new ArrayList<>();
        when(jdbc.query(
            anyString(),
            any(MapSqlParameterSource.class),
            any(RowMapper.class)
        )).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            MapSqlParameterSource parameters = invocation.getArgument(1);
            RowMapper<Object> mapper = invocation.getArgument(2);
            sqlSeen.add(sql);
            if (sql.contains("data_project_storage_workspaces workspace")) {
                return List.of(mapper.mapRow(workspaceRow("READY"), 0));
            }
            if (sql.contains("d.id = :directoryId")) {
                return List.of(mapper.mapRow(
                    directoryRow(11L, null, "", "P-503", true),
                    0
                ));
            }
            if (sql.contains("ORDER BY f.original_name ASC")) {
                assertThat(parameters.getValue("afterFileId")).isNull();
                assertThat(parameters.getValue("limit")).isEqualTo(2);
                return List.of(mapper.mapRow(fileRow(
                    12L,
                    "/nas/private/project-503/design/model.rvt"
                ), 0));
            }
            if (sql.contains("d.id IN (:directoryIds)")) {
                if (!sql.startsWith("WITH RECURSIVE directory_ancestors AS")) {
                    assertThat(parameters.getValue("directoryIds"))
                        .isEqualTo(List.of(12L));
                    return List.of(mapper.mapRow(directoryRow(
                        12L,
                        11L,
                        "design",
                        "设计资料",
                        false,
                        "LEGACY_PATH",
                        false
                    ), 0));
                }
                assertThat(parameters.getValue("directoryIds"))
                    .isEqualTo(List.of(11L, 12L));
                return List.of(
                    mapper.mapRow(
                        directoryRow(11L, null, "", "P-503", true),
                        0
                    ),
                    mapper.mapRow(directoryRow(
                        12L,
                        11L,
                        "design",
                        "设计资料",
                        false,
                        "LEGACY_PATH",
                        false
                    ), 1)
                );
            }
            return List.of();
        });
        when(jdbc.queryForObject(
            anyString(),
            any(MapSqlParameterSource.class),
            any(Class.class)
        )).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            sqlSeen.add(sql);
            return sql.contains("SELECT NOT EXISTS") ? Boolean.TRUE : 1L;
        });

        UnifiedFileDtos.BrowserPage page = new DataHubUnifiedFileQueryGatewayAdapter(jdbc, codec)
            .search(PROJECT_ID, "model", FileSearchScope.PROJECT, null, 1, cursor);

        assertThat(page.currentDirectoryAccess().identity().directoryId())
            .isEqualTo(page.directoryId());
        assertThat(page.currentDirectoryAccess().rowVersion()).isEqualTo(7L);
        assertThat(page.items()).singleElement().satisfies(item -> {
            assertThat(item.name()).isEqualTo("model.rvt");
            assertThat(item.locationLabel()).isEqualTo("P-503 / 设计资料");
            assertThat(item.matchType()).isEqualTo(
                com.zhuoyu.delivery.shared.contract.file.FileSearchMatchType.NAME
            );
            assertThat(item.matchedValue()).isEqualTo("model.rvt");
            assertThat(item.breadcrumbs())
                .extracting(UnifiedFileDtos.Breadcrumb::name)
                .containsExactly("P-503", "设计资料");
            assertThat(item.platformAssetCode()).isNull();
        });
        assertThat(page.total()).isEqualTo(2L);
        assertThat(page.hasMore()).isFalse();
        assertThat(page.nextCursor()).isNull();
        assertThat(page.toString()).doesNotContain("/nas/private/project-503");
        assertThat(sqlSeen.stream()
            .filter(sql -> sql.contains("ORDER BY f.original_name ASC"))
            .toList())
            .singleElement()
            .satisfies(sql -> assertThat(sql)
                .contains("NULL AS logical_path")
                .contains(":exactFileId IS NOT NULL")
                .contains(":exactAssetUuid IS NOT NULL")
                .contains("f.project_id = :projectId")
                .doesNotContain("f.logical_path,"));
        assertThat(sqlSeen).noneMatch(sql -> sql.contains(
            "ORDER BY d.root_node DESC, d.relative_path ASC"
        ));
        assertThat(sqlSeen).noneMatch(sql -> sql.contains("SELECT DISTINCT f.logical_path"));
        assertThat(sqlSeen).noneMatch(sql -> sql.contains("FROM data_asset_project_path_mappings mapping"));
        assertThat(sqlSeen).noneMatch(sql -> sql.contains(
            "d.display_name LIKE :directorySearchPattern"
                + " ESCAPE '!'\nORDER BY"
        ));
    }

    @Test
    void readyProjectSearchResolvesNumericUuidAndOpaqueFileIdentity() throws Exception {
        UnifiedFileOpaqueCodec codec = new UnifiedFileOpaqueCodec();
        String opaque = codec.fileHandle(
            ASSET_UUID,
            FileDirectoryIdentityMode.LEGACY_HYBRID
        );

        assertExactProjectSearch(
            "91",
            91L,
            null,
            com.zhuoyu.delivery.shared.contract.file.FileSearchMatchType.FILE_ID,
            "91"
        );
        assertExactProjectSearch(
            ASSET_UUID,
            null,
            ASSET_UUID,
            com.zhuoyu.delivery.shared.contract.file.FileSearchMatchType.ASSET_UUID,
            ASSET_UUID
        );
        assertExactProjectSearch(
            opaque,
            null,
            ASSET_UUID,
            com.zhuoyu.delivery.shared.contract.file.FileSearchMatchType.OPAQUE_FILE_ID,
            opaque
        );
    }

    @Test
    void chinesePrefixSearchFindsCurrentRegisteredOfficeWithoutARevision() throws Exception {
        String prefix = "智能楼宇专用物联网架构有哪几";
        String name = prefix + "种.docx";
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        var workspace = workspaceRow("READY");
        when(workspace.getLong("project_id")).thenReturn(842L);
        var root = directoryRow(11L, null, "", "C塔", true);
        var folder = directoryRow(12L, 11L, "调研", "调研", false);
        var file = fileRow(145438L, 12L, name, "调研/" + name);
        when(file.getLong("project_id")).thenReturn(842L);
        when(file.getBoolean("nas_read_only")).thenReturn(true);
        var nullRevision = new java.util.concurrent.atomic.AtomicBoolean();
        when(file.getLong("current_revision_id")).thenAnswer(call -> { nullRevision.set(true); return 0L; });
        when(file.wasNull()).thenAnswer(call -> nullRevision.getAndSet(false));
        when(jdbc.query(anyString(), any(MapSqlParameterSource.class), any(RowMapper.class))).thenAnswer(call -> {
            String sql = call.getArgument(0);
            MapSqlParameterSource params = call.getArgument(1);
            RowMapper<Object> mapper = call.getArgument(2);
            if (sql.contains("data_project_storage_workspaces workspace")) return List.of(mapper.mapRow(workspace, 0));
            if (sql.contains("d.id = :directoryId")) return List.of(mapper.mapRow(root, 0));
            if (sql.contains("ORDER BY f.original_name ASC")) {
                assertThat(params.getValue("projectId")).isEqualTo(842L);
                assertThat(params.getValue("searchPattern")).isEqualTo("%" + prefix + "%");
                assertThat(sql).contains("AS nas_read_only", "ne.file_id=f.id", "f.current_revision_id IS NULL",
                    "run.generation=nr.latest_generation", "ni.inventory_pass='COMPLETE'", "SECURITY_BLOCKED");
                return List.of(mapper.mapRow(file, 0));
            }
            if (sql.startsWith("WITH RECURSIVE directory_ancestors AS")) {
                return List.of(mapper.mapRow(root, 0), mapper.mapRow(folder, 1));
            }
            if (sql.contains("d.id IN (:directoryIds)")) return List.of(mapper.mapRow(folder, 0));
            return List.of();
        });
        when(jdbc.queryForObject(anyString(), any(MapSqlParameterSource.class), any(Class.class)))
            .thenAnswer(call -> call.<String>getArgument(0).contains("FROM data_file_resources f") ? 1L : 0L);

        var page = new DataHubUnifiedFileQueryGatewayAdapter(jdbc, new UnifiedFileOpaqueCodec())
            .search(842L, prefix, FileSearchScope.PROJECT, null, 20, null);
        assertThat(page.total()).isEqualTo(1);
        assertThat(page.items()).singleElement().satisfies(entry -> {
            assertThat(entry.name()).isEqualTo(name);
            assertThat(entry.locationLabel()).contains("调研");
            assertThat(entry.access().storageState()).isEqualTo("NAS_READ_ONLY");
            assertThat(entry.access().identity().revisionId()).isNull();
            assertThat(entry.access().allowedActions()).containsExactlyInAnyOrder(
                com.zhuoyu.delivery.shared.contract.file.FileAction.PREVIEW,
                com.zhuoyu.delivery.shared.contract.file.FileAction.DOWNLOAD,
                com.zhuoyu.delivery.shared.contract.file.FileAction.VIEW);
        });
    }

    @Test
    void readyProjectSearchResolvesOnlyTheAuthoritativePlatformAssetCode() throws Exception {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        String platformAssetCode = "QH-IFC-00000001";
        List<String> sqlSeen = new ArrayList<>();
        when(jdbc.query(
            anyString(),
            any(MapSqlParameterSource.class),
            any(RowMapper.class)
        )).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            MapSqlParameterSource parameters = invocation.getArgument(1);
            RowMapper<Object> mapper = invocation.getArgument(2);
            sqlSeen.add(sql);
            if (sql.contains("data_project_storage_workspaces workspace")) {
                return List.of(mapper.mapRow(workspaceRow("READY"), 0));
            }
            if (sql.contains("d.id = :directoryId")) {
                return List.of(mapper.mapRow(
                    directoryRow(11L, null, "", "P-503", true),
                    0
                ));
            }
            if (sql.contains("ORDER BY f.original_name ASC")) {
                assertThat(parameters.getValue("projectId")).isEqualTo(PROJECT_ID);
                assertThat(parameters.getValue("exactPlatformAssetCode"))
                    .isEqualTo(platformAssetCode);
                assertThat(sql)
                    .contains("data_file_platform_asset_codes file_code")
                    .contains("file_code.project_id = f.project_id")
                    .contains("file_code.file_id = f.id")
                    .contains("BINARY file_code.platform_asset_code")
                    .contains("BINARY :exactPlatformAssetCode")
                    .contains("f.project_id = :projectId");
                return List.of(mapper.mapRow(fileRow(
                    91L,
                    12L,
                    "model.rvt",
                    "design/model.rvt",
                    platformAssetCode
                ), 0));
            }
            if (sql.contains("d.id IN (:directoryIds)")) {
                if (!sql.startsWith("WITH RECURSIVE directory_ancestors AS")) {
                    return List.of(mapper.mapRow(directoryRow(
                        12L,
                        11L,
                        "design",
                        "设计资料",
                        false,
                        "LEGACY_PATH",
                        false
                    ), 0));
                }
                return List.of(
                    mapper.mapRow(
                        directoryRow(11L, null, "", "P-503", true),
                        0
                    ),
                    mapper.mapRow(directoryRow(
                        12L,
                        11L,
                        "design",
                        "设计资料",
                        false,
                        "LEGACY_PATH",
                        false
                    ), 1)
                );
            }
            return List.of();
        });
        when(jdbc.queryForObject(
            anyString(),
            any(MapSqlParameterSource.class),
            any(Class.class)
        )).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            sqlSeen.add(sql);
            return sql.contains("FROM data_nas_directory_records") ? 0L : 1L;
        });

        UnifiedFileDtos.BrowserPage page = new DataHubUnifiedFileQueryGatewayAdapter(
            jdbc,
            new UnifiedFileOpaqueCodec()
        ).search(PROJECT_ID, platformAssetCode, FileSearchScope.PROJECT, null, 20, null);

        assertThat(page.items()).singleElement().satisfies(item -> {
            assertThat(item.platformAssetCode()).isEqualTo(platformAssetCode);
            assertThat(item.matchType()).isEqualTo(
                com.zhuoyu.delivery.shared.contract.file.FileSearchMatchType.PLATFORM_ASSET_CODE
            );
            assertThat(item.matchedValue()).isEqualTo(platformAssetCode);
            assertThat(item.breadcrumbs())
                .extracting(UnifiedFileDtos.Breadcrumb::name)
                .containsExactly("P-503", "设计资料");
        });
        assertThat(sqlSeen).noneMatch(sql -> sql.contains("LIKE :exactPlatformAssetCode"));
    }

    @Test
    void platformAssetCodeCannotEscapeTheRequestedDirectoryScope() throws Exception {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        UnifiedFileOpaqueCodec codec = new UnifiedFileOpaqueCodec();
        String platformAssetCode = "QH-IFC-00000001";
        String directoryHandle = codec.directoryHandle(
            NAMESPACE,
            12L,
            FileDirectoryIdentityMode.LEGACY_HYBRID
        );
        List<String> sqlSeen = new ArrayList<>();
        when(jdbc.query(
            anyString(),
            any(MapSqlParameterSource.class),
            any(RowMapper.class)
        )).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            MapSqlParameterSource parameters = invocation.getArgument(1);
            RowMapper<Object> mapper = invocation.getArgument(2);
            sqlSeen.add(sql);
            if (sql.contains("data_project_storage_workspaces workspace")) {
                return List.of(mapper.mapRow(workspaceRow("READY"), 0));
            }
            if (
                sql.contains("d.id = :directoryId")
                    || sql.contains("d.directory_identity_digest = :directoryDigest")
            ) {
                return List.of(mapper.mapRow(directoryRow(
                    12L,
                    11L,
                    "design",
                    "设计资料",
                    false,
                    "LEDGER",
                    false
                ), 0));
            }
            if (sql.contains("ORDER BY f.original_name ASC")) {
                assertThat(parameters.getValue("directoryId")).isEqualTo(12L);
                assertThat(parameters.getValue("exactPlatformAssetCode"))
                    .isEqualTo(platformAssetCode);
                assertThat(sql)
                    .contains("f.project_id = :projectId")
                    .contains("f.logical_directory_id = :directoryId")
                    .contains("BINARY file_code.platform_asset_code")
                    .contains("BINARY :exactPlatformAssetCode");
                return List.of();
            }
            if (sql.startsWith("WITH RECURSIVE directory_ancestors AS")) {
                return List.of(
                    mapper.mapRow(directoryRow(11L, null, "", "P-503", true), 0),
                    mapper.mapRow(directoryRow(
                        12L,
                        11L,
                        "design",
                        "设计资料",
                        false,
                        "LEDGER",
                        false
                    ), 1)
                );
            }
            return List.of();
        });
        when(jdbc.queryForObject(
            anyString(),
            any(MapSqlParameterSource.class),
            any(Class.class)
        )).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            sqlSeen.add(sql);
            return 0L;
        });

        UnifiedFileDtos.BrowserPage page = new DataHubUnifiedFileQueryGatewayAdapter(
            jdbc,
            codec
        ).search(
            PROJECT_ID,
            platformAssetCode,
            FileSearchScope.CURRENT_DIRECTORY,
            directoryHandle,
            20,
            null
        );

        assertThat(page.items()).isEmpty();
        assertThat(sqlSeen.stream()
            .filter(sql -> sql.contains("FROM data_file_resources f"))
            .toList())
            .allSatisfy(sql -> assertThat(sql)
                .contains("f.project_id = :projectId")
                .contains("f.logical_directory_id = :directoryId"));
    }

    private static void assertExactProjectSearch(
        String query,
        Long expectedFileId,
        String expectedAssetUuid,
        com.zhuoyu.delivery.shared.contract.file.FileSearchMatchType expectedType,
        String expectedMatchedValue
    ) throws Exception {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.query(
            anyString(),
            any(MapSqlParameterSource.class),
            any(RowMapper.class)
        )).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            MapSqlParameterSource parameters = invocation.getArgument(1);
            RowMapper<Object> mapper = invocation.getArgument(2);
            if (sql.contains("data_project_storage_workspaces workspace")) {
                return List.of(mapper.mapRow(workspaceRow("READY"), 0));
            }
            if (sql.contains("d.id = :directoryId")) {
                return List.of(mapper.mapRow(
                    directoryRow(11L, null, "", "P-503", true),
                    0
                ));
            }
            if (sql.contains("ORDER BY f.original_name ASC")) {
                assertThat(parameters.getValue("exactFileId"))
                    .isEqualTo(expectedFileId);
                assertThat(parameters.getValue("exactAssetUuid"))
                    .isEqualTo(expectedAssetUuid);
                assertThat(sql)
                    .contains("f.project_id = :projectId")
                    .contains("f.id = :exactFileId")
                    .contains("f.asset_uuid = :exactAssetUuid");
                return List.of(mapper.mapRow(fileRow(
                    91L,
                    12L,
                    "model.rvt",
                    "design/model.rvt"
                ), 0));
            }
            if (sql.contains("d.id IN (:directoryIds)")) {
                if (!sql.startsWith("WITH RECURSIVE directory_ancestors AS")) {
                    return List.of(mapper.mapRow(directoryRow(
                        12L,
                        11L,
                        "design",
                        "设计资料",
                        false,
                        "LEGACY_PATH",
                        false
                    ), 0));
                }
                return List.of(
                    mapper.mapRow(
                        directoryRow(11L, null, "", "P-503", true),
                        0
                    ),
                    mapper.mapRow(directoryRow(
                        12L,
                        11L,
                        "design",
                        "设计资料",
                        false,
                        "LEGACY_PATH",
                        false
                    ), 1)
                );
            }
            return List.of();
        });
        when(jdbc.queryForObject(
            anyString(),
            any(MapSqlParameterSource.class),
            any(Class.class)
        )).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            return sql.contains("FROM data_nas_directory_records") ? 0L : 1L;
        });

        UnifiedFileDtos.BrowserPage page = new DataHubUnifiedFileQueryGatewayAdapter(
            jdbc,
            new UnifiedFileOpaqueCodec()
        ).search(PROJECT_ID, query, FileSearchScope.PROJECT, null, 20, null);

        assertThat(page.items()).singleElement().satisfies(item -> {
            assertThat(item.matchType()).isEqualTo(expectedType);
            assertThat(item.matchedValue()).isEqualTo(expectedMatchedValue);
            assertThat(item.breadcrumbs())
                .extracting(UnifiedFileDtos.Breadcrumb::name)
                .containsExactly("P-503", "设计资料");
        });
    }

    @Test
    void readyDetailLoadsOnlyTheFilesDirectoryAndItsAncestors() throws Exception {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        List<String> sqlSeen = new ArrayList<>();
        when(jdbc.query(
            anyString(),
            any(MapSqlParameterSource.class),
            any(RowMapper.class)
        )).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            MapSqlParameterSource parameters = invocation.getArgument(1);
            RowMapper<Object> mapper = invocation.getArgument(2);
            sqlSeen.add(sql);
            if (sql.contains("data_project_storage_workspaces workspace")) {
                return List.of(mapper.mapRow(workspaceRow("READY"), 0));
            }
            if (sql.contains("f.asset_uuid = :assetUuid")) {
                return List.of(mapper.mapRow(fileRow(13L, "design/drawings/model.rvt"), 0));
            }
            if (sql.contains("d.id IN (:directoryIds)")) {
                assertThat(parameters.getValue("directoryIds")).isEqualTo(List.of(13L));
                if (!sql.startsWith("WITH RECURSIVE directory_ancestors AS")) {
                    return List.of(mapper.mapRow(directoryRow(
                        13L,
                        12L,
                        "design/drawings",
                        "图纸",
                        false,
                        "LEGACY_PATH",
                        false
                    ), 0));
                }
                return List.of(
                    mapper.mapRow(directoryRow(
                        13L,
                        12L,
                        "design/drawings",
                        "图纸",
                        false,
                        "LEGACY_PATH",
                        false
                    ), 0),
                    mapper.mapRow(directoryRow(
                        12L,
                        11L,
                        "design",
                        "设计资料",
                        false,
                        "LEGACY_PATH",
                        true
                    ), 1),
                    mapper.mapRow(
                        directoryRow(11L, null, "", "P-503", true),
                        2
                    )
                );
            }
            if (sql.contains("FROM data_nas_directory_records d")) {
                return List.of(
                    mapper.mapRow(directoryRow(11L, null, "", "P-503", true), 0),
                    mapper.mapRow(directoryRow(
                        12L,
                        11L,
                        "design",
                        "设计资料",
                        false,
                        "LEGACY_PATH",
                        true
                    ), 1),
                    mapper.mapRow(directoryRow(
                        13L,
                        12L,
                        "design/drawings",
                        "图纸",
                        false,
                        "LEGACY_PATH",
                        false
                    ), 2)
                );
            }
            return List.of();
        });
        when(jdbc.queryForList(anyString(), any(MapSqlParameterSource.class), any(Class.class)))
            .thenAnswer(invocation -> {
                sqlSeen.add(invocation.getArgument(0));
                return List.of();
            });
        when(jdbc.queryForObject(
            anyString(),
            any(MapSqlParameterSource.class),
            any(Class.class)
        )).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            sqlSeen.add(sql);
            return sql.contains("SELECT NOT EXISTS") ? Boolean.TRUE : 0L;
        });
        UnifiedFileOpaqueCodec codec = new UnifiedFileOpaqueCodec();
        AuthoritativeFileThumbnailResolver thumbnails =
            mock(AuthoritativeFileThumbnailResolver.class);
        when(thumbnails.findCurrent(PROJECT_ID, 91L, 73L)).thenReturn(Optional.of(
            new FileThumbnailTarget(
                PROJECT_ID, 91L, 73L, 81L, 82L,
                FileThumbnailSource.BIM_LIGHTWEIGHT, 83L, "image/png",
                "a".repeat(64), 512L, 320, 180,
                java.time.Instant.parse("2026-08-17T12:00:00Z")
            )
        ));

        UnifiedFileDtos.FileDetail detail = new DataHubUnifiedFileQueryGatewayAdapter(
            jdbc, codec, thumbnails
        )
            .detail(
                PROJECT_ID,
                codec.fileHandle(ASSET_UUID, FileDirectoryIdentityMode.LEGACY_HYBRID)
            );

        assertThat(detail).isNotNull();
        assertThat(detail.name()).isEqualTo("model.rvt");
        assertThat(detail.locationLabel()).isEqualTo("P-503 / 设计资料 / 图纸");
        assertThat(detail.thumbnail()).isNotNull();
        assertThat(detail.thumbnail().source()).isEqualTo(FileThumbnailSource.BIM_LIGHTWEIGHT);
        assertThat(detail.thumbnail().revisionId()).isEqualTo(
            detail.access().identity().revisionId()
        );
        assertThat(sqlSeen.stream()
            .filter(sql -> sql.contains("f.asset_uuid = :assetUuid"))
            .toList())
            .singleElement()
            .satisfies(sql -> assertThat(sql)
                .contains("NULL AS logical_path")
                .doesNotContain("f.logical_path,"));
        assertThat(sqlSeen.stream()
            .filter(sql -> sql.startsWith("WITH RECURSIVE directory_ancestors AS"))
            .toList())
            .singleElement()
            .satisfies(sql -> assertThat(sql)
                .startsWith("WITH RECURSIVE directory_ancestors AS")
                .contains("JOIN directory_ancestors child")
                .contains("d.project_id = :projectId"));
        assertThat(sqlSeen).noneMatch(sql -> sql.contains(
            "ORDER BY d.root_node DESC, d.relative_path ASC"
        ));
        assertThat(sqlSeen).noneMatch(sql -> sql.contains("SELECT DISTINCT f.logical_path"));
        assertThat(sqlSeen).noneMatch(sql -> sql.contains("FROM data_asset_project_path_mappings mapping"));
    }

    @Test
    void readyLegacyPathHandleRemainsStableAfterTheDirectoryIsRenamedAndMoved() throws Exception {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        UnifiedFileOpaqueCodec codec = new UnifiedFileOpaqueCodec();
        String oldHandle = codec.legacyPathDirectoryHandle(NAMESPACE, "design");
        String storedDigest = codec.directoryDigest(
            oldHandle,
            FileDirectoryIdentityMode.LEGACY_HYBRID
        );
        when(jdbc.query(
            anyString(),
            any(MapSqlParameterSource.class),
            any(RowMapper.class)
        )).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            MapSqlParameterSource parameters = invocation.getArgument(1);
            RowMapper<Object> mapper = invocation.getArgument(2);
            if (sql.contains("data_project_storage_workspaces workspace")) {
                return List.of(mapper.mapRow(workspaceRow("READY"), 0));
            }
            if (sql.contains("d.directory_identity_digest = :directoryDigest")) {
                return List.of(mapper.mapRow(directoryRow(
                    12L,
                    14L,
                    "archive/renamed-design",
                    "更名后的设计资料",
                    false,
                    "LEGACY_PATH",
                    false,
                    storedDigest
                ), 0));
            }
            if (sql.startsWith("WITH RECURSIVE directory_ancestors AS")) {
                assertThat(parameters.getValue("directoryIds")).isEqualTo(List.of(12L));
                return List.of(
                    mapper.mapRow(directoryRow(
                        12L,
                        14L,
                        "archive/renamed-design",
                        "更名后的设计资料",
                        false,
                        "LEGACY_PATH",
                        false,
                        storedDigest
                    ), 0),
                    mapper.mapRow(directoryRow(
                        14L,
                        11L,
                        "archive",
                        "归档",
                        false
                    ), 1),
                    mapper.mapRow(
                        directoryRow(11L, null, "", "P-503", true),
                        2
                    )
                );
            }
            if (sql.contains("d.id = :directoryId")) {
                if (Long.valueOf(14L).equals(parameters.getValue("directoryId"))) {
                    return List.of(mapper.mapRow(directoryRow(
                        14L,
                        11L,
                        "archive",
                        "归档",
                        false
                    ), 0));
                }
                return List.of(mapper.mapRow(
                    directoryRow(11L, null, "", "P-503", true),
                    0
                ));
            }
            return List.of();
        });
        when(jdbc.queryForObject(
            anyString(),
            any(MapSqlParameterSource.class),
            any(Class.class)
        )).thenAnswer(invocation -> invocation.<String>getArgument(0).contains("SELECT NOT EXISTS")
            ? Boolean.TRUE
            : 0L);

        UnifiedFileDtos.BrowserPage page = new DataHubUnifiedFileQueryGatewayAdapter(jdbc, codec)
            .entries(PROJECT_ID, oldHandle, 20, null);

        assertThat(page.directoryId()).isEqualTo(oldHandle);
        assertThat(page.breadcrumbs()).extracting(UnifiedFileDtos.Breadcrumb::name)
            .containsExactly("P-503", "归档", "更名后的设计资料");
        assertThat(page.breadcrumbs()).extracting(UnifiedFileDtos.Breadcrumb::directoryId)
            .endsWith(oldHandle);
    }

    @Test
    void readyBreadcrumbsAcceptASchemaValidTreeDeeperThanTheOld256NodeGuard()
        throws Exception {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        UnifiedFileOpaqueCodec codec = new UnifiedFileOpaqueCodec();
        long leafId = 311L;
        String leafPath = "x/".repeat(299) + "x";
        String leafHandle = codec.directoryHandle(
            NAMESPACE,
            leafId,
            FileDirectoryIdentityMode.LEGACY_HYBRID
        );
        when(jdbc.query(
            anyString(),
            any(MapSqlParameterSource.class),
            any(RowMapper.class)
        )).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            RowMapper<Object> mapper = invocation.getArgument(2);
            if (sql.contains("data_project_storage_workspaces workspace")) {
                return List.of(mapper.mapRow(workspaceRow("READY"), 0));
            }
            if (sql.contains("d.directory_identity_digest = :directoryDigest")) {
                return List.of(mapper.mapRow(directoryRow(
                    leafId,
                    leafId - 1,
                    leafPath,
                    "x",
                    false
                ), 0));
            }
            if (sql.startsWith("WITH RECURSIVE directory_ancestors AS")) {
                List<Object> rows = new ArrayList<>();
                rows.add(mapper.mapRow(directoryRow(
                    11L,
                    null,
                    "",
                    "P-503",
                    true
                ), 0));
                for (int level = 1; level <= 300; level++) {
                    long id = 11L + level;
                    long parentId = id - 1;
                    String path = "x/".repeat(level - 1) + "x";
                    rows.add(mapper.mapRow(directoryRow(
                        id,
                        parentId,
                        path,
                        "x",
                        false
                    ), level));
                }
                return rows;
            }
            return List.of();
        });
        when(jdbc.queryForObject(
            anyString(),
            any(MapSqlParameterSource.class),
            any(Class.class)
        )).thenReturn(0L);

        UnifiedFileDtos.BrowserPage page = new DataHubUnifiedFileQueryGatewayAdapter(
            jdbc,
            codec
        ).entries(PROJECT_ID, leafHandle, 20, null);

        assertThat(page.breadcrumbs()).hasSize(301);
        assertThat(page.breadcrumbs().getLast().directoryId()).isEqualTo(leafHandle);
        assertThat(leafPath).hasSize(599);
    }

    @Test
    void fallbackSearchTreatsANullScopeAsProjectScope() throws Exception {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        List<String> sqlSeen = new ArrayList<>();
        when(jdbc.query(
            anyString(),
            any(MapSqlParameterSource.class),
            any(RowMapper.class)
        )).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            RowMapper<Object> mapper = invocation.getArgument(2);
            sqlSeen.add(sql);
            if (sql.contains("data_project_storage_workspaces workspace")) {
                return List.of(mapper.mapRow(workspaceRow("FALLBACK"), 0));
            }
            if (sql.contains("ORDER BY d.root_node DESC, d.relative_path ASC")) {
                return List.of(
                    mapper.mapRow(directoryRow(11L, null, "", "P-503", true), 0),
                    mapper.mapRow(directoryRow(
                        12L,
                        11L,
                        "design",
                        "设计资料",
                        false,
                        "LEGACY_PATH",
                        false
                    ), 1)
                );
            }
            return List.of();
        });
        when(jdbc.queryForList(anyString(), any(MapSqlParameterSource.class), any(Class.class)))
            .thenAnswer(invocation -> {
                sqlSeen.add(invocation.getArgument(0));
                return List.of();
            });
        when(jdbc.queryForObject(
            anyString(),
            any(MapSqlParameterSource.class),
            any(Class.class)
        )).thenAnswer(invocation -> {
            sqlSeen.add(invocation.getArgument(0));
            return 0L;
        });

        UnifiedFileDtos.BrowserPage page = new DataHubUnifiedFileQueryGatewayAdapter(
            jdbc,
            new UnifiedFileOpaqueCodec()
        ).search(PROJECT_ID, "设计", null, null, 20, null);

        assertThat(page.items()).extracting(UnifiedFileDtos.BrowserEntry::name)
            .containsExactly("设计资料");
        assertThat(sqlSeen).noneMatch(sql -> sql.contains("SELECT NOT EXISTS"));
        assertThat(sqlSeen).anyMatch(sql -> sql.contains(
            "ORDER BY d.root_node DESC, d.relative_path ASC"
        ));
    }

    @Test
    void fallbackWorkspaceKeepsTheLegacyLogicalPathProjection() throws Exception {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        UnifiedFileOpaqueCodec codec = new UnifiedFileOpaqueCodec();
        List<String> sqlSeen = new ArrayList<>();
        when(jdbc.query(
            anyString(),
            any(MapSqlParameterSource.class),
            any(RowMapper.class)
        )).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            RowMapper<Object> mapper = invocation.getArgument(2);
            sqlSeen.add(sql);
            if (sql.contains("data_project_storage_workspaces workspace")) {
                return List.of(mapper.mapRow(workspaceRow("FALLBACK"), 0));
            }
            if (sql.contains("ORDER BY d.root_node DESC, d.relative_path ASC")) {
                return List.of(mapper.mapRow(
                    directoryRow(11L, null, "", "P-503", true),
                    0
                ));
            }
            return List.of();
        });
        when(jdbc.queryForList(anyString(), any(MapSqlParameterSource.class), any(Class.class)))
            .thenAnswer(invocation -> {
                String sql = invocation.getArgument(0);
                sqlSeen.add(sql);
                if (sql.contains("FROM data_asset_project_path_mappings mapping")) {
                    return List.of("/nas/private/project-503");
                }
                if (sql.contains("SELECT DISTINCT f.logical_path")) {
                    return List.of("/nas/private/project-503/design/drawings/model.rvt");
                }
                return List.of();
            });
        when(jdbc.queryForObject(
            anyString(),
            any(MapSqlParameterSource.class),
            any(Class.class)
        )).thenAnswer(invocation -> {
            sqlSeen.add(invocation.getArgument(0));
            return 0L;
        });

        UnifiedFileDtos.BrowserPage page = new DataHubUnifiedFileQueryGatewayAdapter(jdbc, codec)
            .root(PROJECT_ID, 20, null);

        assertThat(page.items()).singleElement().satisfies(item -> {
            assertThat(item.name()).isEqualTo("design");
            assertThat(item.access().identity().directoryId()).isEqualTo(
                codec.legacyPathDirectoryHandle(NAMESPACE, "design")
            );
        });
        assertThat(page.currentDirectoryAccess().identity().directoryId())
            .isEqualTo(page.directoryId());
        assertThat(page.currentDirectoryAccess().rowVersion()).isEqualTo(7L);
        assertThat(page.toString()).doesNotContain("/nas/private/project-503");
        assertThat(sqlSeen).noneMatch(sql -> sql.contains("SELECT NOT EXISTS"));
        assertThat(sqlSeen).anyMatch(sql -> sql.contains(
            "ORDER BY d.root_node DESC, d.relative_path ASC"
        ));
        assertThat(sqlSeen).anyMatch(sql -> sql.contains("SELECT DISTINCT f.logical_path"));
    }

    private static ResultSet workspaceRow(String projectionState) throws Exception {
        return workspaceRow(projectionState, 7L);
    }

    private static ResultSet workspaceRow(
        String projectionState,
        long projectionGeneration
    ) throws Exception {
        ResultSet row = mock(ResultSet.class);
        when(row.getLong("project_id")).thenReturn(PROJECT_ID);
        when(row.getString("namespace_key")).thenReturn(NAMESPACE);
        when(row.getLong("root_directory_id")).thenReturn(11L);
        when(row.getString("storage_mode")).thenReturn("LEGACY_HYBRID");
        when(row.getString("directory_projection_state")).thenReturn(projectionState);
        when(row.getLong("directory_projection_generation"))
            .thenReturn(projectionGeneration);
        return row;
    }

    private static ResultSet directoryRow(
        Long id,
        Long parentId,
        String relativePath,
        String displayName,
        boolean root
    ) throws Exception {
        return directoryRow(
            id,
            parentId,
            relativePath,
            displayName,
            root,
            "STORED_ID",
            false
        );
    }

    private static ResultSet directoryRow(
        Long id,
        Long parentId,
        String relativePath,
        String displayName,
        boolean root,
        String legacyIdentitySource,
        boolean hasChildren
    ) throws Exception {
        return directoryRow(
            id,
            parentId,
            relativePath,
            displayName,
            root,
            legacyIdentitySource,
            hasChildren,
            "LEGACY_PATH".equals(legacyIdentitySource)
                ? new UnifiedFileOpaqueCodec().directoryDigest(
                    new UnifiedFileOpaqueCodec().legacyPathDirectoryHandle(
                        NAMESPACE,
                        relativePath
                    ),
                    FileDirectoryIdentityMode.LEGACY_HYBRID
                )
                : null
        );
    }

    private static ResultSet directoryRow(
        Long id,
        Long parentId,
        String relativePath,
        String displayName,
        boolean root,
        String legacyIdentitySource,
        boolean hasChildren,
        String legacyAliasDigest
    ) throws Exception {
        ResultSet row = mock(ResultSet.class);
        when(row.getLong("id")).thenReturn(id);
        when(row.getLong("parent_id")).thenReturn(parentId == null ? 0L : parentId);
        when(row.wasNull()).thenReturn(parentId == null);
        when(row.getString("relative_path")).thenReturn(relativePath);
        when(row.getString("display_name")).thenReturn(displayName);
        when(row.getBoolean("root_node")).thenReturn(root);
        when(row.getInt("sort_order")).thenReturn(0);
        when(row.getString("legacy_identity_source")).thenReturn(legacyIdentitySource);
        when(row.getString("directory_identity_digest")).thenReturn(
            directoryDigest(id)
        );
        when(row.getString("legacy_alias_digest")).thenReturn(legacyAliasDigest);
        when(row.getBoolean("has_children")).thenReturn(hasChildren);
        when(row.getLong("row_version")).thenReturn(7L);
        return row;
    }

    private static String directoryDigest(Long id) {
        UnifiedFileOpaqueCodec codec = new UnifiedFileOpaqueCodec();
        String handle = codec.directoryHandle(
            NAMESPACE,
            id,
            FileDirectoryIdentityMode.LEGACY_HYBRID
        );
        return codec.directoryDigest(handle, FileDirectoryIdentityMode.LEGACY_HYBRID);
    }

    private static ResultSet fileRow(Long directoryId, String logicalPath) throws Exception {
        return fileRow(91L, directoryId, "model.rvt", logicalPath);
    }

    private static ResultSet fileRow(
        Long fileId,
        Long directoryId,
        String name,
        String logicalPath
    ) throws Exception {
        return fileRow(fileId, directoryId, name, logicalPath, null);
    }

    private static ResultSet fileRow(
        Long fileId,
        Long directoryId,
        String name,
        String logicalPath,
        String platformAssetCode
    ) throws Exception {
        ResultSet row = mock(ResultSet.class);
        when(row.getLong("file_row_id")).thenReturn(fileId);
        when(row.getLong("project_id")).thenReturn(PROJECT_ID);
        when(row.getString("asset_uuid")).thenReturn(ASSET_UUID);
        when(row.getString("platform_asset_code")).thenReturn(platformAssetCode);
        when(row.getString("original_name")).thenReturn(name);
        when(row.getString("file_kind")).thenReturn("MODEL");
        when(row.getString("mime_type")).thenReturn("application/octet-stream");
        when(row.getLong("size_bytes")).thenReturn(1024L);
        when(row.getInt("revision_no")).thenReturn(1);
        when(row.getString("version_label")).thenReturn("V1");
        when(row.getString("discipline")).thenReturn("ARCH");
        when(row.getString("business_tag")).thenReturn("MODEL");
        when(row.getLong("logical_directory_id")).thenReturn(directoryId);
        when(row.getString("logical_path")).thenReturn(logicalPath);
        when(row.getLong("current_revision_id")).thenReturn(73L);
        when(row.getString("created_by_name")).thenReturn("创建人");
        when(row.getString("modified_by_name")).thenReturn("修改人");
        when(row.getInt("active_count")).thenReturn(0);
        when(row.getInt("readable_count")).thenReturn(0);
        when(row.getString("preview_state")).thenReturn("NOT_AVAILABLE");
        when(row.getString("model_state")).thenReturn("NOT_READY");
        when(row.wasNull()).thenReturn(false);
        return row;
    }

    private static String base64(String value) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(
            value.getBytes(StandardCharsets.UTF_8)
        );
    }
}
