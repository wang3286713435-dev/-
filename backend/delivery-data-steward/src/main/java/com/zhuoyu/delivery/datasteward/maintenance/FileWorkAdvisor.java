package com.zhuoyu.delivery.datasteward.maintenance;

import com.zhuoyu.delivery.datasteward.storage.StorageService;
import com.zhuoyu.delivery.datasteward.storage.port.ObjectificationReadPort;
import java.io.InputStream;
import java.lang.reflect.Method;
import org.aopalliance.intercept.MethodInterceptor;
import org.springframework.aop.support.AopUtils;
import org.springframework.aop.support.StaticMethodMatcherPointcutAdvisor;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.io.InputStreamResource;
import org.springframework.core.io.Resource;

final class FileWorkAdvisor extends StaticMethodMatcherPointcutAdvisor {
    FileWorkAdvisor(FileWorkGate gate) {
        setOrder(Ordered.HIGHEST_PRECEDENCE + 100);
        setAdvice((MethodInterceptor) invocation -> {
            Method method = AopUtils.getMostSpecificMethod(invocation.getMethod(), invocation.getThis().getClass());
            FileWork annotation = annotation(method, invocation.getThis().getClass());
            try (var work = gate.open(annotation.value())) {
                return retainResource(invocation.proceed(), gate);
            }
        });
    }

    @Override public boolean matches(Method method, Class<?> targetClass) {
        return method.getDeclaringClass() != Object.class
            && annotation(AopUtils.getMostSpecificMethod(method, targetClass), targetClass) != null;
    }

    private static FileWork annotation(Method method, Class<?> targetClass) {
        FileWork annotation = AnnotatedElementUtils.findMergedAnnotation(method, FileWork.class);
        return annotation == null ? AnnotatedElementUtils.findMergedAnnotation(targetClass, FileWork.class) : annotation;
    }

    private static Object retainResource(Object result, FileWorkGate gate) throws Exception {
        if (result instanceof InputStream stream) return gate.openStream(() -> stream);
        if (result instanceof StorageService.StoredResource source) {
            return new StorageService.StoredResource(track(source.resource(), gate), source.contentType(),
                source.contentLength(), source.provider(), source.storageStatus(), source.readSource(),
                source.fallbackUsed(), source.fallbackReason(), source.storageHealth(), source.objectReadable(),
                source.userMessage());
        }
        if (result instanceof StorageService.StoredRangeResource source) {
            return new StorageService.StoredRangeResource(track(source.resource(), gate), source.contentType(),
                source.totalLength(), source.offset(), source.contentLength());
        }
        if (result instanceof StorageService.VerifiedBimArtifactV2PayloadContent source) {
            return new StorageService.VerifiedBimArtifactV2PayloadContent(
                gate.openStream(source::inputStream), source.checksum(), source.contentType(), source.sizeBytes());
        }
        if (result instanceof ObjectificationReadPort.ObjectRange source) {
            return new ObjectificationReadPort.ObjectRange(gate.openStream(source::inputStream),
                source.projectId(), source.fileId(), source.revisionId(), source.sourceRevisionObjectId(),
                source.sourceObjectVersionId(), source.sourceStorageObjectId(), source.sourcePhysicalObjectVersionId(),
                source.totalSizeBytes(), source.offset(), source.length(), source.contentType(),
                source.sourceFormat(), source.checksum());
        }
        return result;
    }

    private static Resource track(Resource resource, FileWorkGate gate) throws Exception {
        return new InputStreamResource(gate.openStream(resource::getInputStream));
    }
}
