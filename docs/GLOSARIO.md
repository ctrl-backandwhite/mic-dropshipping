# Glosario: español del negocio → inglés del código

El código (clases, métodos, variables, módulos y pruebas) se escribe **en inglés**. Los comentarios, la documentación y los
textos de `@DisplayName` siguen **en español**. Antes de ponerle nombre a algo, búscalo aquí: lo mismo se llama igual en
todas partes.

## Vocabulario

| Español | En el código | Ojo |
|---|---|---|
| pedido | `order` | |
| comprador | `buyer` | |
| proveedor | `supplier` | la fábrica de 1688 |
| socio | `partner` | API para terceros |
| bulto | `parcel` | lo que lleva una guía |
| paquete | `package` | la caja de un producto, con sus medidas |
| envío | `shipping` / `shipment` | el concepto / un envío concreto |
| guía | `waybill` | |
| seguimiento | `tracking` | |
| transportista | `carrier` | |
| canal | `channel` | la línea del transportista |
| tarifa | `rate` | |
| tramo | `tier` | por cantidad |
| porte, flete | `freight` | lo que se cobra por llevarlo |
| aduana | `customs` | |
| partida | `tariff line`, `hsCode` | |
| arancel | `duty` | |
| impuesto · IVA | `tax` · `vat` | |
| IVA de una venta (dentro del precio, al recibir o ninguno) | `SaleTax` · `SaleTaxMode` | `gross` = con IVA; `net` = sin él |
| recargo | `surcharge` | |
| margen · ganancia | `margin` · `profit` | |
| rebaja, descuento | `discount` | |
| campaña · cupón | `campaign` · `coupon` | |
| monedero · recarga | `wallet` · `topUp` / `recharge` | |
| cobro · pago · reembolso | `charge` · `payment` · `refund` | |
| divisa | `currency` | |
| ficha | `productSheet` | la del producto |
| eje · talla | `axis` · `size` | de una variante |
| almacén | `warehouse` | |
| grupo de salida | `dispatchGroup` | lo que sale junto del almacén |
| aviso | `notice` | `notification` si es la entidad que se guarda |
| cerrojo | `lock` | |
| huella | `fingerprint` | |

## Lo que NO se traduce

Son nombres que salen del código. Cambiarlos rompería la web, la app, a los socios o los datos guardados:

- campos JSON de la API (`margenInternoPct`, `canalAdmisible`…), rutas y parámetros;
- tablas y columnas: el campo Java va en inglés y la columna se fija con `@Column(name = "…")`;
- valores de enum guardados en la base o enviados por la API (`PENDIENTE`, `BULTO`…);
- temas y mensajes de Kafka, claves de caché y claves de configuración.

Si al renombrar un campo solo cambia un lado de un mapeador, MapStruct **lo deja vacío y solo avisa**
(«Unmapped target property»). Se enlaza a mano con `@Mapping`.

## Clases renombradas el 24-dic-2026

Para encontrar una clase por su nombre anterior, en el historial, las notas o los registros.

| Antes | Ahora |
|---|---|
| `AccesoConGoogle` | `GoogleSignIn` |
| `AccesoConGoogleRechazadoException` | `GoogleSignInRejectedException` |
| `Acumulador` | `Accumulator` |
| `AdminMedidasDtoIn` | `AdminMeasuresDtoIn` |
| `AdminOrderCanalService` | `AdminOrderChannelService` |
| `AlmacenNoResponde` | `WarehouseUnreachableException` |
| `AnuncioBloqueadoException` | `AnnouncementBlockedException` |
| `AnuncioBusFallidoView` | `FailedBusAnnouncementView` |
| `AnuncioBusScheduler` | `BusAnnouncementScheduler` |
| `ApiSinCookieDeSesionFilter` | `CookielessApiFilter` |
| `Aporte` | `Contribution` |
| `Aviso` | `Notice` |
| `AvisoCreado` | `NoticeCreated` |
| `AvisoDelAlmacenAlPersonal` | `WarehouseStaffNotifier` |
| `AvisoDestino` | `NoticeTarget` |
| `AvisoEnElIdioma` | `LocalizedNotice` |
| `AvisoPendiente` | `PendingNotice` |
| `Bulto` | `Parcel` |
| `BultoDelPedido` | `OrderParcel` |
| `BusAnuncioEstado` | `BusAnnouncementStatus` |
| `CaducidadDePedidosService` | `OrderExpiryService` |
| `CalentamientoDeArranque` | `StartupWarmup` |
| `CanalDelEnvio` | `ShipmentChannel` |
| `CanalDelPedido` | `OrderChannel` |
| `Candidato` | `Candidate` |
| `CatalogoBusConsumer` | `CatalogBusConsumer` |
| `CatalogoBusService` | `CatalogBusPublisher` |
| `Categoria` | `CategoryData` |
| `CategoriaPublicada` | `PublishedCategory` |
| `CategoriasOcultasEnLaApp` | `AppHiddenCategories` |
| `CerrojoDeTrabajosConfig` | `JobLockConfig` |
| `CifradoEnReposoConverter` | `EncryptedAtRestConverter` |
| `Ciudad` | `City` |
| `ClaseDeBulto` | `ParcelClass` |
| `ClienteDeLaPeticion` | `RequestClient` |
| `Cobrados` | `ChargedAmounts` |
| `ColorDeCorreo` | `EmailColor` |
| `CompradorDelPedido` | `OrderBuyer` |
| `CompresorDeImagen` | `ImageCompressor` |
| `Comprimida` | `CompressedImage` |
| `Comprobado` | `Checked` |
| `ConTestigo` | `WithToken` |
| `ConTope` | `WithLimit` |
| `CookiesDeSesionWeb` | `WebSessionCookies` |
| `CorreoOculto` | `MaskedEmail` |
| `Cotizacion` | `Quote` |
| `CubosEnMemoria` | `InMemoryBuckets` |
| `CuentaSinActivarException` | `AccountNotActivatedException` |
| `CuerpoAcotado` | `BoundedBody` |
| `CustomsTernaRow` | `CustomsTripleRow` |
| `DeclaracionDelPedido` | `OrderDeclaration` |
| `DescartesBusConsumer` | `RejectionsBusConsumer` |
| `DesgloseView` | `BreakdownView` |
| `Destino` | `Destination` |
| `Devolucion` | `RefundData` |
| `DivisionDeLugar` | `PlaceDivision` |
| `EfectoEnElEnvio` | `ShippingEffect` |
| `EfectosTrasCommit` | `AfterCommitEffects` |
| `EjeDeVariante` | `VariantAxis` |
| `Entrada` | `Entry` |
| `EnvioParcialException` | `PartialShipmentException` |
| `EspejadoPorEncargo` | `OnDemandMirroring` |
| `EspejadoProgramado` | `ScheduledMirroring` |
| `EstadoDeCompresion` | `CompressionStatus` |
| `EstadoDeEntrada` | `EntryStatus` |
| `EstadoDelAlmacen` | `WarehouseStatus` |
| `EstadoDelEnvio` | `ShipmentState` |
| `EstadoDeOrdenDelAlmacen` | `WarehouseOrderStatus` |
| `EtiquetaDeVariante` | `VariantLabel` |
| `EventoBus` | `BusEvent` |
| `Ficha` | `ProductSheet` |
| `FichaParaTiendaExterna` | `ExternalShopSheet` |
| `FichaRechazadaException` | `ProductSheetRejectedException` |
| `FichaVista` | `ViewedProduct` |
| `FilaDeLaCola` | `QueueRow` |
| `FirmaDeVariante` | `VariantSignature` |
| `FotoDeResena` | `ReviewPhoto` |
| `GeolocalizacionDelCdn` | `CdnGeolocation` |
| `Grupo` | `Group` |
| `GruposDeSalida` | `DispatchGroups` |
| `Guardado` | `Saved` |
| `GuardarRequest` | `SaveRequest` |
| `GuiasDelPedido` | `OrderWaybills` |
| `IdentidadGoogle` | `GoogleIdentity` |
| `IdentificadoresDeProducto` | `ProductIdentifiers` |
| `IdiomaDeLaPeticion` | `RequestLanguage` |
| `Idiomas` | `Languages` |
| `IdTokensDeGoogleConsumidos` | `ConsumedGoogleIdTokens` |
| `ImagenDelProveedor` | `SupplierImage` |
| `ImagenOrigenEspejadaEntity` | `MirroredSourceImageEntity` |
| `ImagenOrigenEspejadaRepository` | `MirroredSourceImageRepository` |
| `Importes` | `Amounts` |
| `Instantanea` | `Snapshot` |
| `InvalidacionDePreciosEntreReplicas` | `CrossReplicaPriceInvalidation` |
| `Lector` | `Reader` |
| `Lectura` | `Reading` |
| `LimitadorDeDescargasPorOrigen` | `PerOriginDownloadLimiter` |
| `LineaDeclarada` | `DeclaredLine` |
| `MarcaDeclarada` | `DeclaredBrand` |
| `MarcaGenerica` | `GenericBrand` |
| `Medida` | `Measure` |
| `MedidasDelPaqueteView` | `PackageMeasuresView` |
| `MedidasDeVariantes` | `VariantMeasures` |
| `MetadatosDeTiendaConverter` | `ShopMetadataConverter` |
| `Metodo` | `ApiMethod` |
| `MotivoCanalNoAdmisible` | `InadmissibleChannelReason` |
| `MotivoSinEnvio` | `NoShippingReason` |
| `NombreDelTransportista` | `CarrierName` |
| `NombreDePais` | `CountryName` |
| `Operacion` | `Operation` |
| `Origen` | `LimitSource` |
| `OrigenDeFicha` | `SheetOrigin` |
| `OrigenDeLaPeticion` | `RequestOrigin` |
| `PaisesDelProducto` | `ProductCountries` |
| `Paquete` | `PackageBox` |
| `PedidosSinPagarScheduler` | `UnpaidOrdersScheduler` |
| `Peticion` | `RequestData` |
| `PieDeCorreo` | `EmailFooter` |
| `PlanDeEnvio` | `ShippingPlan` |
| `PlantillaDeCorreo` | `EmailTemplate` |
| `PorClase` | `ByClass` |
| `PrecalentadorDeCatalogo` | `CatalogWarmer` |
| `PrecioDeLaVisita` | `VisitPrice` |
| `ProductoCertificado` | `CertifiedProduct` |
| `ProductoDescartado` | `RejectedProduct` |
| `ProductoRetirado` | `WithdrawnProduct` |
| `ProductosDelAviso` | `NoticeProducts` |
| `ProductoSinFabricante` | `ProductWithoutManufacturer` |
| `ProductoTarifado` | `PricedProduct` |
| `Provincia` | `Province` |
| `PublicarRequest` | `PublishRequest` |
| `ReanunciarAlBusDtoIn` | `ReannounceToBusDtoIn` |
| `ReanuncioView` | `ReannouncementView` |
| `Reautenticacion` | `Reauthentication` |
| `ReencoladoParaComprimir` | `CompressionRequeue` |
| `Refresco` | `Refresh` |
| `RefrescoDtoOut` | `RefreshDtoOut` |
| `Regla` | `Rule` |
| `ReglaDeCanal` | `ChannelRule` |
| `ReglaDeDeclarado` | `DeclaredValueRule` |
| `RepartidorDeAvisosPush` | `PushNoticeDispatcher` |
| `RepartoCapturado` | `CapturedSplit` |
| `RepartoPorClase` | `SplitByClass` |
| `RepartoPorTopeDeclarado` | `SplitByDeclaredCap` |
| `Respuesta` | `Reply` |
| `RevocacionDelSujeto` | `SubjectRevocation` |
| `RevocacionesEnBaseDeDatos` | `DatabaseRevocations` |
| `RevocacionesGuardadas` | `StoredRevocations` |
| `RomanizadorChino` | `ChineseRomanizer` |
| `Ruido` | `Noise` |
| `RutaDeLaPeticion` | `RequestPath` |
| `RutaIndescifrableFilter` | `UndecodablePathFilter` |
| `Seguimiento` | `TrackingData` |
| `SeguimientoDelAlmacenScheduler` | `WarehouseTrackingScheduler` |
| `SesionRequeridaException` | `SessionRequiredException` |
| `SesionWebFilter` | `WebSessionFilter` |
| `SesionWebService` | `WebSessionService` |
| `SinCookieDeSesion` | `NoSessionCookie` |
| `SinMarcado` | `NoMarkup` |
| `SlugDeProducto` | `ProductSlug` |
| `Sondeo` | `Poll` |
| `Sugerencia` | `Suggestion` |
| `Sugerencias` | `Suggestions` |
| `TallaCanonica` | `CanonicalSize` |
| `Terna` | `Triple` |
| `TestigoVerificado` | `VerifiedToken` |
| `TextoDeAviso` | `NoticeText` |
| `TextoDeFichaChina` | `ChineseProductSheetText` |
| `TextoDelProveedor` | `SupplierText` |
| `TextoTraducido` | `TranslatedText` |
| `TipoDeLinea` | `LineType` |
| `TopeDePagina` | `PageSizeLimit` |
| `Topes` | `Limits` |
| `TramiteNormal` | `RegularClearance` |
| `Tramo` | `Tier` |
| `Unidad` | `Unit` |
| `Unidades` | `Units` |
| `UnionEuropea` | `EuropeanUnion` |
| `ValorDeclaradoDelPedido` | `OrderDeclaredValue` |
| `Variante` | `VariantData` |
| `Veredicto` | `Verdict` |
| `Verificacion` | `Verification` |
| `VerificadorIdTokenGoogle` | `GoogleIdTokenVerifier` |
| `VigilanteDeRebajas` | `PromotionWatcher` |
| `VitrinaDelInvitado` | `GuestShowcase` |
