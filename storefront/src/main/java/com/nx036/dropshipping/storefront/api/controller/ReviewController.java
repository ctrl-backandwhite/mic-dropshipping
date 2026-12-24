package com.nx036.dropshipping.storefront.api.controller;

import com.nx036.dropshipping.catalog.domain.model.ProductReview;
import com.nx036.dropshipping.storefront.api.ReviewApi;
import com.nx036.dropshipping.storefront.api.dto.in.CreateReviewDtoIn;
import com.nx036.dropshipping.storefront.api.dto.out.ReviewItemDtoOut;
import com.nx036.dropshipping.storefront.api.dto.out.ReviewListDtoOut;
import com.nx036.dropshipping.storefront.api.exception.ReviewImageException;
import com.nx036.dropshipping.storefront.api.mapper.ReviewDtoMapper;
import com.nx036.dropshipping.storefront.application.usecase.ProductReviewUseCase;
import com.nx036.dropshipping.storefront.domain.port.ReviewImageStore;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * DROP-445: public product reviews with pagination + histogram. Pure
 * implementation of {@link ReviewApi}: injects the {@link ReviewDtoMapper} +
 * {@link ProductReviewUseCase}; maps the use-case read model to the DtoOut;
 * no business logic, no manual mapping.
 */
@RestController
@RequestMapping("/api/catalog/products/{productId}/reviews")
@RequiredArgsConstructor
public class ReviewController implements ReviewApi {

    private final ReviewDtoMapper mapper;
    private final ProductReviewUseCase useCase;

    @Override
    public ResponseEntity<ReviewListDtoOut> list(UUID productId, int page, int size, Short minRating) {
        return ResponseEntity.ok(mapper.toListDtoOut(useCase.list(productId, page, size, minRating)));
    }

    @Override
    public ResponseEntity<ReviewItemDtoOut> create(UUID productId, CreateReviewDtoIn req, Authentication auth) {
        return publish(productId, req, List.of(), auth);
    }

    @Override
    public ResponseEntity<ReviewItemDtoOut> createWithImages(UUID productId, CreateReviewDtoIn review,
            List<MultipartFile> images, Authentication auth) {
        // Los campos de fichero vacíos (un navegador manda una parte `images` vacía si no se eligió nada) no
        // cuentan. El tope de 4 se mira ANTES de leer ni un byte: son las fotos de más las que cuestan.
        List<MultipartFile> realOnes = images == null ? List.of() : images.stream().filter(f -> !f.isEmpty()).toList();
        if (realOnes.size() > ReviewImageStore.MAX_PHOTOS) {
            throw ReviewImageException.tooMany(realOnes.size());
        }
        List<byte[]> bytes = new ArrayList<>();
        for (MultipartFile f : realOnes) {
            try {
                bytes.add(f.getBytes());
            } catch (IOException e) {
                throw ReviewImageException.invalid("No se pudo leer el fichero subido");
            }
        }
        return publish(productId, review, bytes, auth);
    }

    private ResponseEntity<ReviewItemDtoOut> publish(UUID productId, CreateReviewDtoIn req, List<byte[]> photos,
            Authentication auth) {
        // El nombre y el país del autor los pone el servidor desde el perfil del usuario autenticado (en el
        // use case), NO el cuerpo de la petición: así no se puede publicar una reseña suplantando a otro.
        UUID userId = UUID.fromString(auth.getName());
        ProductReview model = ProductReview.builder().rating(req.getRating()).title(req.getTitle()).body(req.getBody())
                .language(req.getLanguage()).build();
        return new ResponseEntity<>(mapper.toItem(useCase.create(productId, model, userId, photos)),
                HttpStatus.CREATED);
    }
}
