package com.nx036.dropshipping.api.exception;

import com.nx036.dropshipping.common.domain.enums.MessageCode;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.filter.AssignableTypeFilter;

import java.util.ArrayList;
import java.util.List;

/** Todos los mensajes de la aplicación: los de cada enum que implementa {@link MessageCode}, en cualquier módulo. */
final class MessageCatalog {

    private MessageCatalog() {
    }

    static List<MessageCode> all() {
        ClassPathScanningCandidateComponentProvider scanner = new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AssignableTypeFilter(MessageCode.class));
        List<MessageCode> all = new ArrayList<>();
        scanner.findCandidateComponents("com.nx036.dropshipping").forEach(found -> {
            try {
                Object[] constants = Class.forName(found.getBeanClassName()).getEnumConstants();
                for (Object constant : constants) {
                    all.add((MessageCode) constant);
                }
            } catch (ClassNotFoundException e) {
                throw new IllegalStateException(e);
            }
        });
        return all;
    }
}
