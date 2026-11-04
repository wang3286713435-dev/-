package com.zhuoyu.delivery.datasteward.nas.initialization;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** Standalone backportable test guard; no current-content/V116 capability or schema is required. */
final class NasIntakeMysqlTestGuard {
    static DriverManagerDataSource verify(String url) throws Exception {
        var target=java.util.regex.Pattern.compile("jdbc:mysql://127\\.0\\.0\\.1:([0-9]{4,5})/mysql\\?allowPublicKeyRetrieval=true&useSSL=false")
            .matcher(url==null?"":url);
        if(!target.matches())throw new IllegalArgumentException("Exact disposable loopback MySQL URL required");
        int port=Integer.parseInt(target.group(1));
        if(port<1024 || port>65535 || port==3306)throw new IllegalArgumentException("Disposable port required");
        String cid=required("NAS_CURRENT_MYSQL_CONTAINER","[0-9a-f]{64}"),uuid=required("NAS_CURRENT_MYSQL_SERVER_UUID","[0-9a-f-]{36}");
        String version=System.getenv().getOrDefault("NAS_CURRENT_MYSQL_VERSION","8.0.39");
        String image=switch(version) {
            case "8.0.39" -> "sha256:ccb8f749bb5e59f9f8f03bf7282c7ef27a93a1814a24f0a8a926fb4e19b7fb97";
            case "8.4.10" -> "sha256:8dbcf531a03aade657e181b9cf2f1d1803ce621a1d55610cb44cb531ab7d7db6";
            default -> throw new IllegalArgumentException("Unsupported owned test MySQL");
        };
        Path docker=Path.of(System.getenv().getOrDefault("NAS_CURRENT_DOCKER","/Users/vc/.docker/bin/docker"));
        if(!docker.isAbsolute() || !docker.toRealPath().toFile().canExecute())throw new IllegalArgumentException("Docker unavailable");
        String format="{\"id\":{{json .Id}},\"image\":{{json .Image}},\"labels\":{{json .Config.Labels}},\"ports\":{{json .NetworkSettings.Ports}},\"running\":{{json .State.Running}}}";
        Process process=new ProcessBuilder(docker.toString(),"inspect","--format",format,cid)
            .redirectError(ProcessBuilder.Redirect.DISCARD).start();
        try {
            if(!process.waitFor(5,TimeUnit.SECONDS) || process.exitValue()!=0)throw new IllegalArgumentException("Owned inspection failed");
            byte[] bytes=process.getInputStream().readNBytes(8193);if(bytes.length>8192)throw new IllegalArgumentException("Inspection limit exceeded");
            var state=new ObjectMapper().readTree(bytes);var ports=state.path("ports").path("3306/tcp");
            if(!cid.equals(state.path("id").asText()) || !image.equals(state.path("image").asText()) || !state.path("running").asBoolean()
                || !"nas-current-retirement-20261104".equals(state.path("labels").path("com.zhuoyu.owner").asText())
                || !ports.isArray() || ports.size()!=1 || !"127.0.0.1".equals(ports.get(0).path("HostIp").asText())
                || !Integer.toString(port).equals(ports.get(0).path("HostPort").asText()))throw new IllegalArgumentException("Owned MySQL identity mismatch");
        } finally {if(process.isAlive())process.destroyForcibly();}
        var source=new DriverManagerDataSource(url,"root","");
        var actual=new JdbcTemplate(source).queryForMap("SELECT @@server_uuid AS server_uuid,@@version AS server_version");
        if(!uuid.equals(actual.get("server_uuid")) || !version.equals(actual.get("server_version")))
            throw new IllegalArgumentException("Owned MySQL server identity mismatch");
        return source;
    }
    private static String required(String name,String pattern) {
        String value=System.getenv(name);if(value==null || !value.matches(pattern))throw new IllegalArgumentException("Missing owned MySQL identity: "+name);
        return value;
    }
}
