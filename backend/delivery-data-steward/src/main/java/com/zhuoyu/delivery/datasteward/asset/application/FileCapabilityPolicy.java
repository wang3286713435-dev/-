package com.zhuoyu.delivery.datasteward.asset.application;

import com.zhuoyu.delivery.shared.contract.file.FileAction;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Set;
import org.springframework.stereotype.Component;

@Component
public class FileCapabilityPolicy {

    private static final Set<FileAction> OBJECT_ACTIVE_ACTIONS = Set.of(
        FileAction.VIEW,
        FileAction.PREVIEW,
        FileAction.DOWNLOAD,
        FileAction.UPLOAD_VERSION,
        FileAction.COPY,
        FileAction.MOVE,
        FileAction.RENAME,
        FileAction.SWITCH_CURRENT,
        FileAction.TRASH,
        FileAction.ZIP
    );

    public Decision decide(Input input) {
        EnumSet<FileAction> allowed = EnumSet.noneOf(FileAction.class);
        if (input == null || !input.registered()) {
            allowed.add(FileAction.VIEW);
            return new Decision(Set.copyOf(allowed), "文件尚未登记，请等待扫描入库");
        }

        Set<FileAction> grants = input.grantedActions() == null
            ? Set.of()
            : input.grantedActions();
        if (grants.contains(FileAction.VIEW)) {
            allowed.add(FileAction.VIEW);
        }

        String lifecycle = normalize(input.lifecycleState());
        String storage = normalize(input.storageState());
        if ("QUARANTINED".equals(lifecycle)) {
            if ("OBJECT_STORED".equals(storage) && grants.contains(FileAction.RESTORE)) {
                allowed.add(FileAction.RESTORE);
            }
            return new Decision(Set.copyOf(allowed), "文件已在回收站");
        }
        if (!"ACTIVE".equals(lifecycle)) {
            return new Decision(Set.copyOf(allowed), "文件当前不可操作");
        }

        if ("OBJECT_REPAIR_REQUIRED".equals(storage) || "OBJECT_UNREADABLE".equals(storage)) {
            return new Decision(Set.copyOf(allowed), "对象本体待修复，请在数据质量中处理");
        }
        if ("OBJECT_STORED".equals(storage)) {
            for (FileAction action : OBJECT_ACTIVE_ACTIONS) {
                if (grants.contains(action)) {
                    allowed.add(action);
                }
            }
            return new Decision(Set.copyOf(allowed), null);
        }

        if ("NAS_ONLY".equals(storage) && "SOURCE_ACTIVE".equals(normalize(input.sourceState()))) {
            if (grants.contains(FileAction.DOWNLOAD)) {
                allowed.add(FileAction.DOWNLOAD);
            }
            return new Decision(Set.copyOf(allowed), "文件尚未对象化，仅保留受控下载");
        }
        return new Decision(Set.copyOf(allowed), "源文件当前不可读，请在数据质量中处理");
    }

    private static String normalize(String value) {
        return value == null ? "" : value.trim().toUpperCase(Locale.ROOT);
    }

    public record Input(
        boolean registered,
        String lifecycleState,
        String storageState,
        String sourceState,
        Set<FileAction> grantedActions
    ) {
    }

    public record Decision(
        Set<FileAction> allowedActions,
        String disabledReason
    ) {
    }
}
