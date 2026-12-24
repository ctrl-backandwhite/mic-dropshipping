package com.nx036.dropshipping.identity.api.mapper;

import com.nx036.dropshipping.identity.api.dto.in.AdminUserEditDtoIn;
import com.nx036.dropshipping.identity.api.dto.in.CreateAdminUserDtoIn;
import com.nx036.dropshipping.identity.api.dto.in.RegisterDtoIn;
import com.nx036.dropshipping.identity.api.dto.out.AdminUserCreatedDtoOut;
import com.nx036.dropshipping.identity.api.dto.out.AdminUserDtoOut;
import com.nx036.dropshipping.identity.api.dto.out.AdminUserPageDtoOut;
import com.nx036.dropshipping.identity.api.dto.out.MeDtoOut;
import com.nx036.dropshipping.identity.domain.model.User;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

import java.util.List;
import java.util.Set;

/**
 * API-layer mapper for the Auth/User cluster: translates between the transport
 * DTOs and the {@link User} domain model. Injected in every controller of the
 * cluster. The enum {@code role} is exposed as a String in the DTOs (frontend
 * contract); the model carries it as the {@code UserRole} enum.
 */
@Mapper(componentModel = "spring")
public interface UserDtoMapper {

    /* ============ Model -> DtoOut ============ */

    @Mapping(target = "id", source = "user.id")
    @Mapping(target = "email", source = "user.email")
    @Mapping(target = "role", expression = "java(user.getRole() != null ? user.getRole().name() : null)")
    @Mapping(target = "active", source = "user.active")
    @Mapping(target = "displayName", source = "user.displayName")
    @Mapping(target = "firstName", source = "user.firstName")
    @Mapping(target = "lastName1", source = "user.lastName1")
    @Mapping(target = "lastName2", source = "user.lastName2")
    @Mapping(target = "fullName", expression = "java(fullName(user))")
    @Mapping(target = "companyName", source = "user.companyName")
    @Mapping(target = "phone", source = "user.phone")
    @Mapping(target = "country", source = "user.country")
    @Mapping(target = "language", source = "user.language")
    @Mapping(target = "avatarUrl", source = "user.avatarUrl")
    @Mapping(target = "createdAt", source = "user.createdAt")
    @Mapping(target = "lastLogin", source = "user.lastLogin")
    @Mapping(target = "authorities", source = "authorities")
    MeDtoOut toMeDtoOut(User user, Set<String> authorities);

    /**
     * Nombre completo del usuario para mostrar en el perfil: concatena nombre + primer apellido +
     * segundo apellido (ignorando los vacíos). Si no hay partes, cae al {@code displayName}.
     */
    default String fullName(User user) {
        if (user == null) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        appendPart(sb, user.getFirstName());
        appendPart(sb, user.getLastName1());
        appendPart(sb, user.getLastName2());
        return sb.isEmpty() ? user.getDisplayName() : sb.toString();
    }

    private void appendPart(StringBuilder sb, String part) {
        if (part != null && !part.isBlank()) {
            if (!sb.isEmpty()) {
                sb.append(' ');
            }
            sb.append(part.trim());
        }
    }

    @Mapping(target = "id", source = "id")
    @Mapping(target = "email", source = "email")
    @Mapping(target = "role", expression = "java(model.getRole() != null ? model.getRole().name() : null)")
    @Mapping(target = "active", source = "active")
    @Mapping(target = "displayName", source = "displayName")
    @Mapping(target = "companyName", source = "companyName")
    @Mapping(target = "country", source = "country")
    @Mapping(target = "language", source = "language")
    @Mapping(target = "lockedUntil", source = "lockedUntil")
    @Mapping(target = "failedLoginCount", source = "failedLoginCount")
    @Mapping(target = "lastLogin", source = "lastLogin")
    @Mapping(target = "createdAt", source = "createdAt")
    AdminUserDtoOut toAdminDtoOut(User model);

    List<AdminUserDtoOut> toAdminDtoOutList(List<User> models);

    @Mapping(target = "id", source = "id")
    AdminUserCreatedDtoOut toCreatedDtoOut(User model);

    /* ============ DtoIn -> Model ============ */

    @Mapping(target = "id", ignore = true)
    @Mapping(target = "passwordHash", ignore = true)
    @Mapping(target = "role", ignore = true)
    @Mapping(target = "active", ignore = true)
    @Mapping(target = "activationCode", ignore = true)
    @Mapping(target = "activationCodeExpiresAt", ignore = true)
    @Mapping(target = "activationAttempts", ignore = true)
    @Mapping(target = "failedLoginCount", ignore = true)
    @Mapping(target = "lockedUntil", ignore = true)
    @Mapping(target = "lastLogin", ignore = true)
    @Mapping(target = "phone", ignore = true)
    @Mapping(target = "avatarUrl", ignore = true)
    @Mapping(target = "totp", ignore = true)
    @Mapping(target = "resetTokens", ignore = true)
    @Mapping(target = "totpEnabled", ignore = true)
    @Mapping(target = "createdAt", ignore = true)
    @Mapping(target = "updatedAt", ignore = true)
    @Mapping(target = "createdBy", ignore = true)
    @Mapping(target = "updatedBy", ignore = true)
    @Mapping(target = "email", source = "email")
    @Mapping(target = "displayName", source = "displayName")
    @Mapping(target = "firstName", source = "firstName")
    @Mapping(target = "lastName1", source = "lastName1")
    @Mapping(target = "lastName2", source = "lastName2")
    @Mapping(target = "companyName", source = "companyName")
    @Mapping(target = "country", source = "country")
    @Mapping(target = "language", source = "language")
    User toDomain(RegisterDtoIn dtoIn);

    @Mapping(target = "id", ignore = true)
    @Mapping(target = "passwordHash", ignore = true)
    @Mapping(target = "role", ignore = true)
    @Mapping(target = "active", ignore = true)
    @Mapping(target = "activationCode", ignore = true)
    @Mapping(target = "activationCodeExpiresAt", ignore = true)
    @Mapping(target = "activationAttempts", ignore = true)
    @Mapping(target = "failedLoginCount", ignore = true)
    @Mapping(target = "lockedUntil", ignore = true)
    @Mapping(target = "lastLogin", ignore = true)
    @Mapping(target = "companyName", ignore = true)
    @Mapping(target = "country", ignore = true)
    @Mapping(target = "language", ignore = true)
    @Mapping(target = "phone", ignore = true)
    @Mapping(target = "avatarUrl", ignore = true)
    @Mapping(target = "totp", ignore = true)
    @Mapping(target = "resetTokens", ignore = true)
    @Mapping(target = "totpEnabled", ignore = true)
    @Mapping(target = "createdAt", ignore = true)
    @Mapping(target = "updatedAt", ignore = true)
    @Mapping(target = "createdBy", ignore = true)
    @Mapping(target = "updatedBy", ignore = true)
    @Mapping(target = "firstName", ignore = true)
    @Mapping(target = "lastName1", ignore = true)
    @Mapping(target = "lastName2", ignore = true)
    @Mapping(target = "email", source = "email")
    @Mapping(target = "displayName", source = "displayName")
    User toDomain(CreateAdminUserDtoIn req);

    /** Builds a sparse {@link User} carrying only the inline-editable fields. */
    @Mapping(target = "id", ignore = true)
    @Mapping(target = "email", ignore = true)
    @Mapping(target = "passwordHash", ignore = true)
    @Mapping(target = "role", ignore = true)
    @Mapping(target = "active", ignore = true)
    @Mapping(target = "activationCode", ignore = true)
    @Mapping(target = "activationCodeExpiresAt", ignore = true)
    @Mapping(target = "activationAttempts", ignore = true)
    @Mapping(target = "failedLoginCount", ignore = true)
    @Mapping(target = "lockedUntil", ignore = true)
    @Mapping(target = "lastLogin", ignore = true)
    @Mapping(target = "phone", ignore = true)
    @Mapping(target = "avatarUrl", ignore = true)
    @Mapping(target = "totp", ignore = true)
    @Mapping(target = "resetTokens", ignore = true)
    @Mapping(target = "totpEnabled", ignore = true)
    @Mapping(target = "createdAt", ignore = true)
    @Mapping(target = "updatedAt", ignore = true)
    @Mapping(target = "createdBy", ignore = true)
    @Mapping(target = "updatedBy", ignore = true)
    @Mapping(target = "firstName", ignore = true)
    @Mapping(target = "lastName1", ignore = true)
    @Mapping(target = "lastName2", ignore = true)
    @Mapping(target = "displayName", source = "displayName")
    @Mapping(target = "companyName", source = "companyName")
    @Mapping(target = "country", source = "country")
    @Mapping(target = "language", source = "language")
    User toDomain(AdminUserEditDtoIn dtoIn);

    /** Assembles the paged admin-users response from the page slice + total count. */
    default AdminUserPageDtoOut toAdminPageDtoOut(List<User> pageItems, int total, int page, int size) {
        return AdminUserPageDtoOut.builder().items(toAdminDtoOutList(pageItems)).totalElements(total)
                .totalPages((int) Math.ceil((double) total / Math.max(1, size))).page(page).size(size).build();
    }
}
