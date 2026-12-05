package duoc.example.gestionoportunidades.ui.oportunidades

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import duoc.example.gestionoportunidades.data.repository.AuthRepository
import duoc.example.gestionoportunidades.data.repository.OportunidadRepository
import duoc.example.gestionoportunidades.data.repository.OrganizacionRepository
import duoc.example.gestionoportunidades.model.Oportunidad
import duoc.example.gestionoportunidades.model.Organizacion
import duoc.example.gestionoportunidades.model.Usuario
import duoc.example.gestionoportunidades.ui.auth.SesionManager
import duoc.example.gestionoportunidades.util.CampoOportunidad
import duoc.example.gestionoportunidades.util.Catalogos
import duoc.example.gestionoportunidades.util.Permisos
import duoc.example.gestionoportunidades.util.Validaciones
import duoc.example.gestionoportunidades.util.ValidacionesFormularios
import duoc.example.gestionoportunidades.util.comoFechaCorta
import duoc.example.gestionoportunidades.util.comoHora
import duoc.example.gestionoportunidades.util.comoHoraOrNull
import duoc.example.gestionoportunidades.util.fechaCortaAMillis
import duoc.example.gestionoportunidades.util.hoyComoFechaCorta
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.LocalTime

// FormularioOportunidadViewModel: lógica detrás del formulario de crear/editar oportunidad.
//
// Responsabilidad:
// - Manejar el estado de los 11 campos del formulario (valores + errores por campo).
// - Validar en tiempo real (en cada tecla) y al presionar "Guardar" (validación completa).
// - Cargar los datos existentes en modo edición (y verificar permisos de acceso).
// - Guardar en Room (crear o actualizar) con la lógica de negocio:
//   - El ejecutivo que crea queda como responsable.
//   - El supervisor que crea DEBE elegir un ejecutivo como responsable (el backend exige responsable).
//   - Si la fecha no cambió respecto a la original, se conserva la hora (no se resetea a medianoche).
// - Eliminar la oportunidad (solo en modo edición, con permisos y reglas del repositorio).
// - Cargar la lista de organizaciones para el dropdown (reactivo: si se agrega una org,
//   el dropdown se actualiza solo).
//
// Patrón MVVM:
// - Recibe 2 repositorios por inyección (desde AppViewModelProvider.Factory → AppContainer).
// - Expone un único StateFlow<FormularioUiState> que la Screen observa.
// - No conoce Composables ni contiene reglas de validación: todas viven en util/ (Validaciones.kt y
//   ValidacionesFormularios.kt); el ViewModel solo las llama y guarda el resultado en el estado.
//
// ¿Por qué los campos numéricos (publicoEsperado, costoReferencial) son String en el UiState?
// Porque el campo de texto del formulario trabaja con String. Si se guardaran como Int/Double
// en el UiState, cada tecla ("1", "12", "123") requeriría una conversión y un manejo de
// "campo vacío" (que no es ni 0 ni null). Al ser String, el campo vacío es simplemente "".
// La conversión a Int/Double se hace una sola vez al guardar (s.publicoEsperado.toInt()).
//
// ¿Por qué SavedStateHandle?
// Porque la ruta tiene un argumento "id" (default = -1).
// - id = -1 → modo CREAR (campos vacíos, fechaDeteccion = hoy)
// - id > 0 → modo EDITAR (carga los datos de Room)

// Estado completo del formulario que la Screen observa.
//
// ¿Por qué un solo data class y no varios StateFlows?
// Porque los campos están relacionados (la validación de fechaTermino depende de fechaInicio).
// Al estar en un solo objeto, el ViewModel puede validarlos todos a la vez y emitir
// un solo update (atómico). Con StateFlows separados, habría actualizaciones parciales.
data class FormularioUiState(
    // --- CAMPOS DEL FORMULARIO (valores actuales) ---
    // Nombre de la oportunidad (texto libre, 3-80 caracteres)
    val nombre: String = "",
    // Tipo de evento (dropdown: "Feria municipal", "Jornada de beneficios", etc.)
    val tipoEvento: String = "",
    // Id de la organización seleccionada (null = no seleccionada)
    val idOrganizacion: Long? = null,
    // Fecha de detección en formato "dd/MM/yyyy" (String para el campo de texto)
    val fechaDeteccion: String = "",
    // Fecha de inicio del evento en formato "dd/MM/yyyy"
    val fechaInicio: String = "",
    // Fecha de término del evento en formato "dd/MM/yyyy"
    val fechaTermino: String = "",
    // Comuna donde se realiza el evento (texto libre)
    val comuna: String = "",
    // Público esperado (String: se convierte a Int al guardar). Máx 7 dígitos.
    val publicoEsperado: String = "",
    // Prioridad: "Alta", "Media" o "Baja" (default "Media")
    val prioridad: String = "Media",
    // Costo referencial en CLP (String: se convierte a Double al guardar). Máx 10 dígitos.
    val costoReferencial: String = "",
    // Observaciones (texto libre, máx 500 caracteres, opcional)
    val observaciones: String = "",

    // --- Campos agregados (HU-03, HU-04, HU-08, HU-10, HU-11) ---
    // Horario del evento: "HH:mm". Se combina con las fechas al guardar (ver aMillisConHora).
    val horaInicio: String = "09:00",
    val horaTermino: String = "18:00",
    val descripcion: String = "",
    val fuenteInformacion: String = "",
    // Chips: siempre tienen un valor, por eso no necesitan validación.
    val potencialComercial: String = "Medio",
    val afinidad: String = "Media",
    val publicoObjetivo: String = "",
    val condicionesParticipacion: String = "",
    val requisitos: String = "",
    // String porque viene de un campo de texto; se convierte a Int al guardar.
    val espaciosDisponibles: String = "0",
    // Responsable (ejecutivo asignado). El backend lo exige: un ejecutivo que crea queda como
    // responsable automáticamente; un supervisor que crea debe elegirlo aquí (null = sin elegir).
    val idResponsable: Long? = null,

    // --- ERRORES DE VALIDACIÓN ---
    // Mapa de campo → mensaje de error. Si un campo no tiene clave en el mapa, es válido.
    // Se actualiza en tiempo real (al escribir) y al presionar "Guardar" (validación completa).
    val errores: Map<CampoOportunidad, String> = emptyMap(),

    // --- DATOS DE APOYO ---
    // Lista de organizaciones para el dropdown (viene de Room, se actualiza en tiempo real)
    val organizaciones: List<Organizacion> = emptyList(),
    // Ejecutivos disponibles para el selector de responsable (solo se cargan si requiereResponsable).
    val ejecutivos: List<Usuario> = emptyList(),
    // true si el selector de responsable se muestra y es obligatorio:
    // solo cuando un SUPERVISOR crea una oportunidad (en edición el responsable no cambia aquí).
    val requiereResponsable: Boolean = false,

    // --- ESTADO DE LA PANTALLA ---
    // true si es modo edición (id > 0). Cambia el texto del botón y muestra "Eliminar".
    val esEdicion: Boolean = false,
    // true mientras se cargan los datos de Room (solo en modo edición)
    val cargando: Boolean = false,
    // true si el usuario no tiene permiso para editar esta oportunidad
    val sinAcceso: Boolean = false,
    // true mientras se escribe en Room (spinner en el botón de guardar)
    val guardando: Boolean = false,
    // true después del guardado exitoso (dispara el banner + retorno automático)
    val guardadoExitoso: Boolean = false,
    // Mensaje de error general (no por campo): "No se pudo guardar", "Tu sesión expiró", etc.
    val mensajeError: String? = null,
    // true si el usuario puede eliminar (solo en edición + estado "Identificada" + permisos)
    val puedeEliminar: Boolean = false,
    // true después de la eliminación exitosa (dispara el banner + navegación a la lista)
    val eliminado: Boolean = false
)

class FormularioOportunidadViewModel(
    // SavedStateHandle: contiene el argumento "id" de la ruta de navegación.
    // -1 = crear nuevo (default), > 0 = editar esa oportunidad.
    savedStateHandle: SavedStateHandle,

    // Repositorio de oportunidades: para obtener (edición), guardar y eliminar.
    private val oportunidadRepository: OportunidadRepository,

    // Repositorio de organizaciones: para cargar la lista del dropdown.
    // No es private porque se usa dentro del init (fuera del alcance de las funciones).
    organizacionRepository: OrganizacionRepository,

    // Repositorio de usuarios: para cargar los ejecutivos del selector de responsable.
    // Tiene valor por defecto (igual que los repositorios) para no romper quien construye este
    // ViewModel con solo dos repositorios; AppViewModelProvider lo inyecta desde AppContainer.
    authRepository: AuthRepository = AuthRepository()
) : ViewModel() {

    // El id de la oportunidad a editar, o -1 si es creación nueva.
    // Se extrae una sola vez del SavedStateHandle (sobrevive a rotación de pantalla).
    private val idEdicion: Long = savedStateHandle.get<Long>("id") ?: -1L

    // La oportunidad ORIGINAL (antes de editar). Se usa para:
    // 1. Conservar la hora original si la fecha no cambió (aMillis).
    // 2. Conservar el estado (no se cambia desde el formulario).
    // 3. Conservar el idResponsable (no se reasigna desde el formulario).
    // null en modo creación.
    private var original: Oportunidad? = null

    // Estado mutable del formulario.
    // En modo edición: cargando = true (muestra spinner hasta que se cargan los datos).
    // En modo creación: fechaDeteccion se pre-llena con hoy (conveniencia: la detección
    // casi siempre es "hoy" o "ayer", no hace falta que el usuario elija la fecha).
    private val _uiState = MutableStateFlow(
        FormularioUiState(
            esEdicion = idEdicion > 0,
            cargando = idEdicion > 0,
            fechaDeteccion = hoyComoFechaCorta(),  // Pre-llena con la fecha de hoy
            // El supervisor que CREA debe elegir responsable (el backend no acepta oportunidades sin responsable)
            requiereResponsable = idEdicion <= 0 && SesionManager.getRol() == "SUPERVISOR"
        )
    )

    // Estado inmutable (público): la Screen solo puede leer/observar.
    val uiState: StateFlow<FormularioUiState> = _uiState.asStateFlow()

    // --- INICIALIZACIÓN ---
    init {
        // 1. Cargar la lista de organizaciones para el dropdown (reactivo).
        // collect: se re-ejecuta cada vez que Room emite un cambio (si se agrega/elimina una org).
        // Esto significa que si el supervisor crea una org nueva mientras el ejecutivo
        // tiene el formulario abierto, el dropdown se actualiza solo.
        viewModelScope.launch {
            organizacionRepository.obtenerTodas().collect { lista ->
                _uiState.update { it.copy(organizaciones = lista) }
            }
        }

        // 2. Si el supervisor está creando, cargar los ejecutivos para el selector de responsable.
        if (_uiState.value.requiereResponsable) {
            viewModelScope.launch {
                authRepository.obtenerEjecutivos().collect { lista ->
                    _uiState.update { it.copy(ejecutivos = lista) }
                }
            }
        }

        // 3. Si es modo edición, cargar los datos de la oportunidad existente.
        if (idEdicion > 0) cargarParaEdicion()
    }

    // Carga los datos de la oportunidad existente para pre-llenar el formulario.
    // También verifica permisos: si el usuario no puede ver esta oportunidad,
    // se pone sinAcceso = true y la Screen muestra un mensaje de error.
    private fun cargarParaEdicion() {
        viewModelScope.launch {
            // Obtener la oportunidad por id (consulta puntual, no reactiva)
            val op = oportunidadRepository.obtenerPorId(idEdicion)
            val usuario = SesionManager.usuarioActual

            // Verificar: ¿existe la oportunidad? ¿hay sesión? ¿tiene permiso?
            if (op == null || usuario == null ||
                !Permisos.puedeVerOportunidad(usuario.rol, usuario.idUsuario, op.idResponsable)
            ) {
                // Sin acceso: se detiene la carga y se muestra el mensaje en la Screen
                _uiState.update { it.copy(cargando = false, sinAcceso = true) }
                return@launch
            }

            // Guardar la oportunidad original (para conservar hora, estado y responsable)
            original = op

            // Pre-llenar todos los campos con los datos existentes.
            // Las fechas se convierten de Long (ms) a String "dd/MM/yyyy" (comoFechaCorta).
            // El costo se convierte de Double a String (toLong().toString() para evitar "850000.0").
            _uiState.update {
                it.copy(
                    cargando = false,
                    nombre = op.nombre,
                    tipoEvento = op.tipoEvento,
                    idOrganizacion = op.idOrganizacion,
                    fechaDeteccion = op.fechaDeteccion.comoFechaCorta(),
                    fechaInicio = op.fechaInicio.comoFechaCorta(),
                    fechaTermino = op.fechaTermino.comoFechaCorta(),
                    comuna = op.comuna,
                    publicoEsperado = op.publicoEsperado.toString(),
                    prioridad = op.prioridad,
                    costoReferencial = op.costoReferencial.toLong().toString(),
                    observaciones = op.observaciones,
                    horaInicio = op.fechaInicio.comoHora(),
                    horaTermino = op.fechaTermino.comoHora(),
                    descripcion = op.descripcion,
                    fuenteInformacion = op.fuenteInformacion,
                    potencialComercial = op.potencialComercial,
                    afinidad = op.afinidad,
                    publicoObjetivo = op.publicoObjetivo,
                    condicionesParticipacion = op.condicionesParticipacion,
                    requisitos = op.requisitos,
                    espaciosDisponibles = op.espaciosDisponibles.toString(),
                    // Calcular si se puede eliminar:
                    // 1. Debe estar en estado "Identificada" (regla del repositorio)
                    // 2. El usuario debe tener permiso (Permisos.puedeEliminarOportunidad)
                    puedeEliminar = op.estado == "Identificada" &&
                            Permisos.puedeEliminarOportunidad(usuario.rol, usuario.idUsuario, op.idResponsable)
                )
            }
        }
    }

    // --- EVENTOS DE LA PANTALLA: al editar un campo se borra su error ---

    // Función genérica que actualiza un campo y limpia su error de validación.
    //
    // ¿Por qué limpiar el error al escribir?
    // Porque si el usuario corrige el campo (ej: escribe el nombre que estaba vacío),
    // el error "El nombre es obligatorio" debería desaparecer de inmediato.
    // No hay que esperar a presionar "Guardar" para que se limpie.
    //
    // Parámetros:
    // - campo: el campo que se está editando (null = no limpiar errores, ej: prioridad)
    // - cambio: lambda que transforma el estado (it.copy(nombre = v), etc.)
    private fun editar(campo: CampoOportunidad?, cambio: (FormularioUiState) -> FormularioUiState) =
        _uiState.update { actual ->
            val nuevo = cambio(actual)
            // Si se indica un campo, se elimina su error del mapa (si existía)
            // Si campo es null (prioridad), no se limpia nada (no tiene error propio)
            if (campo != null) nuevo.copy(errores = nuevo.errores - campo) else nuevo
        }

    // --- CALLBACKS DE CADA CAMPO ---
    // Cada uno llama a editar() con el campo correspondiente.
    // La Screen los conecta con onValorChange / onSeleccion de los componentes.

    // Nombre: texto libre
    fun onNombreChange(v: String) = editar(CampoOportunidad.NOMBRE) { it.copy(nombre = v) }

    // Tipo de evento: selección desde dropdown
    fun onTipoChange(v: String) = editar(CampoOportunidad.TIPO) { it.copy(tipoEvento = v) }

    // Organización: selección desde dropdown (pasa el id, no el objeto)
    fun onOrganizacionChange(id: Long) = editar(CampoOportunidad.ORGANIZACION) { it.copy(idOrganizacion = id) }

    // Responsable: selección desde dropdown de ejecutivos (pasa el id del usuario)
    fun onResponsableChange(id: Long) = editar(CampoOportunidad.RESPONSABLE) { it.copy(idResponsable = id) }

    // Fecha de detección: selección desde date picker (formato "dd/MM/yyyy")
    fun onDeteccionChange(v: String) = editar(CampoOportunidad.DETECCION) { it.copy(fechaDeteccion = v) }

    // Fecha de inicio: selección desde date picker
    fun onInicioChange(v: String) = editar(CampoOportunidad.INICIO) { it.copy(fechaInicio = v) }

    // Fecha de término: selección desde date picker
    fun onTerminoChange(v: String) = editar(CampoOportunidad.TERMINO) { it.copy(fechaTermino = v) }

    // Comuna: texto libre
    fun onComunaChange(v: String) = editar(CampoOportunidad.COMUNA) { it.copy(comuna = v) }

    // Público esperado: solo acepta dígitos y máx 7 caracteres (filtro en Validaciones.kt).
    // Esto evita que el usuario escriba letras o números absurdos (> 10 millones).
    // La validación completa (debe ser > 0) la hace ValidacionesFormularios.validarOportunidad() al guardar.
    fun onPublicoChange(v: String) =
        editar(CampoOportunidad.PUBLICO) { it.copy(publicoEsperado = Validaciones.filtrarSoloDigitos(v, 7)) }

    // Prioridad: no tiene campo de error propio (siempre hay una seleccionada, default "Media").
    // Por eso campo = null (no limpia nada).
    fun onPrioridadChange(v: String) = editar(null) { it.copy(prioridad = v) }

    // Costo referencial: solo acepta dígitos y máx 10 caracteres (~$2.1 billones CLP).
    // Evita que se escriban puntos decimales (el costo se maneja como entero en la UI).
    fun onCostoChange(v: String) =
        editar(CampoOportunidad.COSTO) { it.copy(costoReferencial = Validaciones.filtrarSoloDigitos(v, 10)) }

    // Observaciones: texto libre (multilinea)
    fun onObservacionesChange(v: String) =
        editar(CampoOportunidad.OBSERVACIONES) { it.copy(observaciones = v) }

    // Limpia el mensaje de error general (lo pone a null).
    // Se llama desde FormularioContenedor después de mostrar el Snackbar.
    fun onHoraInicioChange(v: String) =
        editar(CampoOportunidad.HORA_TERMINO) { it.copy(horaInicio = v) }

    fun onHoraTerminoChange(v: String) =
        editar(CampoOportunidad.HORA_TERMINO) { it.copy(horaTermino = v) }

    fun onDescripcionChange(v: String) =
        editar(CampoOportunidad.DESCRIPCION) { it.copy(descripcion = v) }

    fun onFuenteChange(v: String) =
        editar(CampoOportunidad.FUENTE) { it.copy(fuenteInformacion = v) }

    // editar(null): los chips no tienen error que limpiar.
    fun onPotencialChange(v: String) = editar(null) { it.copy(potencialComercial = v) }

    fun onAfinidadChange(v: String) = editar(null) { it.copy(afinidad = v) }

    fun onPublicoObjetivoChange(v: String) =
        editar(CampoOportunidad.PUBLICO_OBJETIVO) { it.copy(publicoObjetivo = v) }

    fun onCondicionesChange(v: String) =
        editar(CampoOportunidad.CONDICIONES) { it.copy(condicionesParticipacion = v) }

    fun onRequisitosChange(v: String) =
        editar(CampoOportunidad.REQUISITOS) { it.copy(requisitos = v) }

    fun onEspaciosChange(v: String) =
        editar(CampoOportunidad.ESPACIOS) { it.copy(espaciosDisponibles = Validaciones.filtrarSoloDigitos(v, 4)) }

    fun limpiarMensajeError() = _uiState.update { it.copy(mensajeError = null) }

    // --- CONVERSIÓN DE FECHAS ---

    // Convierte una fecha "dd/MM/yyyy" a milisegundos, conservando la hora original si no cambió.
    //
    // ¿Por qué conservar la hora original?
    // Porque Room guarda fechas como timestamp completo (fecha + hora). Si el usuario
    // edita el nombre de la oportunidad sin tocar la fecha, no queremos que la hora
    // se resetee a medianoche. Solo si el usuario CAMBIA la fecha, se usa una hora por defecto.
    //
    // Parámetros:
    // - fecha: la fecha actual del campo (String "dd/MM/yyyy")
    // - original: el timestamp original (Long) o null (modo creación)
    // - horaPorDefecto: la hora a usar si la fecha cambió (o si es creación)
    //   - Detección: MIDNIGHT (00:00) → solo importa el día
    //   - Inicio: 09:00 → hora típica de inicio de eventos
    //   - Término: 18:00 → hora típica de término de eventos
    // Fecha "dd/MM/yyyy" + hora "HH:mm" -> milisegundos. Si la hora no es válida usa la de respaldo.
    private fun aMillisConHora(fecha: String, hora: String, respaldo: LocalTime): Long =
        fecha.fechaCortaAMillis(hora.comoHoraOrNull() ?: respaldo)

    private fun aMillis(fecha: String, original: Long?, horaPorDefecto: LocalTime): Long =
        if (original != null && original.comoFechaCorta() == fecha) original
        else fecha.fechaCortaAMillis(horaPorDefecto)

    // --- GUARDADO ---

    // Valida todos los campos y, si no hay errores, guarda en Room.
    // Se llama desde la Screen cuando el usuario presiona "Guardar".
    fun guardar() {
        val s = _uiState.value

        // Guarda de seguridad: si ya está guardando o ya se guardó, no se re-ejecuta.
        if (s.guardando || s.guardadoExitoso) return

        // Validación completa: si hay errores, se marcan en la UI y se sale.
        // Las reglas viven en ValidacionesFormularios.kt (util/), no en el ViewModel.
        // Los valores NO se borran (están en el UiState, no en remember local).
        val errores = ValidacionesFormularios.validarOportunidad(
            nombre = s.nombre,
            tipoEvento = s.tipoEvento,
            idOrganizacion = s.idOrganizacion,
            fechaDeteccion = s.fechaDeteccion,
            fechaInicio = s.fechaInicio,
            fechaTermino = s.fechaTermino,
            horaInicio = s.horaInicio,
            horaTermino = s.horaTermino,
            comuna = s.comuna,
            publicoEsperado = s.publicoEsperado,
            costoReferencial = s.costoReferencial,
            observaciones = s.observaciones,
            descripcion = s.descripcion,
            fuenteInformacion = s.fuenteInformacion,
            publicoObjetivo = s.publicoObjetivo,
            condicionesParticipacion = s.condicionesParticipacion,
            requisitos = s.requisitos,
            espaciosDisponibles = s.espaciosDisponibles,
            idResponsable = s.idResponsable,
            requiereResponsable = s.requiereResponsable
        )
        if (errores.isNotEmpty()) {
            // Se marcan los errores y se conservan todos los valores escritos
            _uiState.update { it.copy(errores = errores) }
            return
        }

        // Verificar que hay sesión activa (no debería pasar, pero es una guarda)
        val usuario = SesionManager.usuarioActual
        if (usuario == null) {
            _uiState.update { it.copy(mensajeError = "Tu sesión expiró. Vuelve a iniciar sesión.") }
            return
        }

        // Construir el objeto Oportunidad para guardar en Room.
        val base = original  // null en modo creación, la oportunidad existente en modo edición
        val oportunidad = Oportunidad(
            // id: 0 en creación (Room lo genera con autoGenerate), el id original en edición
            idOportunidad = base?.idOportunidad ?: 0,
            // trim(): elimina espacios al inicio/fin (el usuario puede haber presionado espacio)
            nombre = s.nombre.trim(),
            tipoEvento = s.tipoEvento,
            // Fechas: se convierten de "dd/MM/yyyy" a Long (ms), conservando la hora original si no cambió
            fechaDeteccion = aMillis(s.fechaDeteccion, base?.fechaDeteccion, LocalTime.MIDNIGHT),
            // Inicio y término usan la hora elegida en el formulario (HU-08).
            fechaInicio = aMillisConHora(s.fechaInicio, s.horaInicio, LocalTime.of(9, 0)),
            fechaTermino = aMillisConHora(s.fechaTermino, s.horaTermino, LocalTime.of(18, 0)),
            comuna = s.comuna.trim(),
            // Conversión de String a Int (ya validó que es un número positivo)
            publicoEsperado = s.publicoEsperado.toInt(),
            prioridad = s.prioridad,
            // Estado: se conserva el original (no se cambia desde el formulario).
            // En creación: siempre "Identificada" (el primer estado del flujo).
            estado = base?.estado ?: "Identificada",
            // Conversión de String a Double (ya validó que es un número no negativo)
            costoReferencial = s.costoReferencial.toDouble(),
            observaciones = s.observaciones.trim(),
            descripcion = s.descripcion.trim(),
            fuenteInformacion = s.fuenteInformacion.trim(),
            potencialComercial = s.potencialComercial,
            afinidad = s.afinidad,
            publicoObjetivo = s.publicoObjetivo.trim(),
            condicionesParticipacion = s.condicionesParticipacion.trim(),
            requisitos = s.requisitos.trim(),
            espaciosDisponibles = s.espaciosDisponibles.toInt(),
            // checkNotNull: ya validó que idOrganizacion no es null, así que esto no debería fallar
            idOrganizacion = checkNotNull(s.idOrganizacion),
            // Lógica de negocio para el responsable:
            // - Si es edición → se conserva el responsable original (no se reasigna desde el formulario)
            // - Si es creación y el usuario es EJECUTIVO → queda asignado a él
            // - Si es creación y el usuario es SUPERVISOR → el ejecutivo que eligió en el selector
            //   (obligatorio: lo valida ValidacionesFormularios; el backend no acepta sin responsable)
            idResponsable = base?.idResponsable
                ?: if (usuario.rol == "EJECUTIVO") usuario.idUsuario else s.idResponsable
        )

        // Ejecutar el guardado en un hilo de fondo (suspend)
        viewModelScope.launch {
            // Activar el spinner y limpiar errores anteriores
            _uiState.update { it.copy(guardando = true, mensajeError = null) }
            try {
                val guardado = if (base == null) {
                    // Modo CREACIÓN: guardarOportunidad devuelve 0L si la API falló
                    oportunidadRepository.guardarOportunidad(oportunidad) > 0L
                } else {
                    // Modo EDICIÓN: modificarOportunidad devuelve false si la API falló
                    oportunidadRepository.modificarOportunidad(oportunidad)
                }
                _uiState.update {
                    if (guardado) it.copy(guardando = false, guardadoExitoso = true)
                    else it.copy(guardando = false, mensajeError = Catalogos.MENSAJE_ERROR_GUARDADO)
                }
            } catch (e: Exception) {
                // Error de Room: muestra el mensaje en el Snackbar
                _uiState.update {
                    it.copy(guardando = false, mensajeError = "No se pudo guardar: ${e.localizedMessage}")
                }
            }
        }
    }

    // Elimina la oportunidad (solo en modo edición, con permisos y reglas del repositorio).
    // Se llama desde la Screen cuando el usuario confirma el AlertDialog de BotonEliminar.
    fun eliminar() {
        val s = _uiState.value
        // Guarda de seguridad: solo se elimina si es edición, tiene permiso,
        // no está guardando, no se guardó y no se eliminó antes.
        if (!s.esEdicion || !s.puedeEliminar || s.guardando || s.guardadoExitoso || s.eliminado) return

        viewModelScope.launch {
            _uiState.update { it.copy(guardando = true, mensajeError = null) }
            try {
                // Llama al repositorio que aplica las reglas de negocio:
                // - ¿Estado es "Identificada"? Si no → mensaje de error.
                // - ¿Tiene seguimientos? Si sí → mensaje de error.
                // - ¿Tiene evidencias? Si sí → mensaje de error.
                // - Si pasa todo → elimina y devuelve null.
                val motivo = oportunidadRepository.eliminar(idEdicion)
                _uiState.update {
                    if (motivo == null) {
                        // Éxito: se eliminó → dispara banner "Oportunidad eliminada" + navegación
                        it.copy(guardando = false, eliminado = true)
                    } else {
                        // El repositorio devolvió un motivo (no se pudo eliminar)
                        it.copy(guardando = false, mensajeError = motivo)
                    }
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(guardando = false, mensajeError = "No se pudo eliminar: ${e.localizedMessage}")
                }
            }
        }
    }
}