mod archive;
mod vault;
use serde_json::{Value, json};
use std::{
    fs,
    path::PathBuf,
    sync::{Arc, Mutex},
};
use tauri::{Emitter, Manager, State};
use tauri_plugin_dialog::DialogExt;
struct VaultState(Mutex<Option<PathBuf>>);
struct RevisionState(Arc<Mutex<vault::RevisionProbe>>);
fn root(state: &State<'_, VaultState>) -> Result<PathBuf, String> {
    state
        .0
        .lock()
        .map_err(|_| "Workspace is busy.".to_string())?
        .clone()
        .ok_or("Choose a workspace folder first.".into())
}
#[tauri::command]
fn workspace_folder(state: State<'_, VaultState>) -> Result<Option<String>, String> {
    Ok(state
        .0
        .lock()
        .map_err(|_| "Workspace is busy.")?
        .as_ref()
        .map(|path| vault::display_path(path)))
}
#[tauri::command]
fn read_last_section(app: tauri::AppHandle) -> Result<String, String> {
    let path = app
        .path()
        .app_config_dir()
        .map_err(|_| "App settings are unavailable.")?
        .join("ui.json");
    let bytes = match fs::read(path) {
        Ok(bytes) => bytes,
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => return Ok("notes".into()),
        Err(e) => return Err(format!("Could not read app settings: {e}")),
    };
    Ok(serde_json::from_slice::<Value>(&bytes)
        .ok()
        .and_then(|data| {
            data["lastSection"]
                .as_str()
                .filter(|section| matches!(*section, "notes" | "finance"))
                .map(str::to_string)
        })
        .unwrap_or_else(|| "notes".into()))
}
#[tauri::command]
fn save_last_section(app: tauri::AppHandle, section: String) -> Result<(), String> {
    if !matches!(section.as_str(), "notes" | "finance") {
        return Err("Invalid app section.".into());
    }
    let path = app
        .path()
        .app_config_dir()
        .map_err(|_| "App settings are unavailable.")?
        .join("ui.json");
    vault::atomic_write(
        &path,
        &serde_json::to_vec(&json!({"lastSection": section})).unwrap(),
    )
}
/// The theme belongs to this device: the synced settings would lose it when the phone saves them.
fn theme_file(app: &tauri::AppHandle) -> Result<PathBuf, String> {
    Ok(app
        .path()
        .app_config_dir()
        .map_err(|_| "App settings are unavailable.")?
        .join("theme.json"))
}
fn saved_theme(app: &tauri::AppHandle) -> String {
    theme_file(app)
        .ok()
        .and_then(|path| fs::read(path).ok())
        .and_then(|bytes| serde_json::from_slice::<Value>(&bytes).ok())
        .and_then(|data| data["theme"].as_str().map(str::to_string))
        .filter(|theme| matches!(theme.as_str(), "light" | "system"))
        .unwrap_or_else(|| "dark".into())
}
/// The page follows the window through `prefers-color-scheme`, so this is the only switch.
fn apply_theme(app: &tauri::AppHandle, theme: &str) {
    if let Some(window) = app.get_webview_window("main") {
        let _ = window.set_theme(match theme {
            "light" => Some(tauri::Theme::Light),
            "system" => None,
            _ => Some(tauri::Theme::Dark),
        });
        let light = matches!(window.theme(), Ok(tauri::Theme::Light));
        let color = if light { (0xed, 0xf0, 0xf3) } else { (0x15, 0x19, 0x1d) };
        let _ = window.set_background_color(Some(color.into()));
    }
}
#[tauri::command]
fn read_theme(app: tauri::AppHandle) -> String {
    saved_theme(&app)
}
#[tauri::command]
fn save_theme(app: tauri::AppHandle, theme: String) -> Result<(), String> {
    if !matches!(theme.as_str(), "dark" | "light" | "system") {
        return Err("Invalid theme.".into());
    }
    apply_theme(&app, &theme);
    vault::atomic_write(&theme_file(&app)?, &serde_json::to_vec(&json!({"theme": theme})).unwrap())
}
/// Open tabs, the active note and collapsed folders belong to this device, not the synced workspace.
fn view_state_file(app: &tauri::AppHandle) -> Result<PathBuf, String> {
    Ok(app
        .path()
        .app_config_dir()
        .map_err(|_| "App settings are unavailable.")?
        .join("view.json"))
}
#[tauri::command]
fn read_view_state(app: tauri::AppHandle, state: State<'_, VaultState>) -> Result<Value, String> {
    let folder = root(&state)?;
    let saved = fs::read(view_state_file(&app)?)
        .ok()
        .and_then(|bytes| serde_json::from_slice::<Value>(&bytes).ok())
        .unwrap_or(Value::Null);
    Ok(if saved["root"] == json!(folder.to_string_lossy()) { saved["view"].clone() } else { Value::Null })
}
#[tauri::command]
fn save_view_state(app: tauri::AppHandle, state: State<'_, VaultState>, view: Value) -> Result<(), String> {
    let bytes = serde_json::to_vec(&json!({"root": root(&state)?.to_string_lossy(), "view": view})).unwrap();
    if !view.is_object() || bytes.len() > 1_000_000 {
        return Err("Invalid view state.".into());
    }
    vault::atomic_write(&view_state_file(&app)?, &bytes)
}
#[tauri::command]
async fn choose_workspace_folder(
    app: tauri::AppHandle,
    state: State<'_, VaultState>,
) -> Result<Option<String>, String> {
    let Some(folder) = app
        .dialog()
        .file()
        .set_title("Choose your Noter workspace folder")
        .blocking_pick_folder()
    else {
        return Ok(None);
    };
    let path = folder
        .into_path()
        .map_err(|_| "Choose a local folder.")?
        .canonicalize()
        .map_err(|_| "Could not open that folder.")?;
    if !path.is_dir() {
        return Err("Choose a folder.".into());
    }
    // Confirm this folder can be read and is safe before changing the selection. Missing files are
    // reported when the folder opens, where the user can wait for them or open without them.
    if let Err(problem) = vault::load(&path) {
        if vault::missing_files(&path).unwrap_or_default().is_empty() {
            return Err(problem);
        }
    }
    let config = app
        .path()
        .app_config_dir()
        .map_err(|_| "App settings are unavailable.")?
        .join("vault.json");
    vault::atomic_write(&config, &serde_json::to_vec(&json!({"path":path})).unwrap())?;
    *state.0.lock().map_err(|_| "Workspace is busy.")? = Some(path.clone());
    Ok(Some(vault::display_path(&path)))
}
#[tauri::command]
async fn load_workspace(state: State<'_, VaultState>) -> Result<vault::LoadedWorkspace, String> {
    vault::load(&root(&state)?)
}
#[tauri::command]
async fn missing_workspace_files(state: State<'_, VaultState>) -> Result<Vec<String>, String> {
    vault::missing_files(&root(&state)?)
}
#[tauri::command]
async fn accept_missing_files(state: State<'_, VaultState>, paths: Vec<String>) -> Result<(), String> {
    vault::load_without(&root(&state)?, &paths).map(|_| ())
}
#[tauri::command]
async fn prune_backups(state: State<'_, VaultState>) -> Result<(), String> {
    let folder = root(&state)?;
    tauri::async_runtime::spawn_blocking(move || vault::prune_backups(&folder))
        .await
        .map_err(|_| "Could not clean up old copies.")?
}
#[tauri::command]
async fn deleted_notes(state: State<'_, VaultState>) -> Result<Vec<vault::DeletedNote>, String> {
    let folder = root(&state)?;
    tauri::async_runtime::spawn_blocking(move || vault::deleted_notes(&folder))
        .await
        .map_err(|_| "Could not read deleted notes.")?
}
#[tauri::command]
async fn workspace_revision(
    state: State<'_, VaultState>,
    probe: State<'_, RevisionState>,
    force: bool,
) -> Result<String, String> {
    let folder = root(&state)?;
    let probe = Arc::clone(&probe.0);
    tauri::async_runtime::spawn_blocking(move || {
        probe
            .lock()
            .map_err(|_| "Workspace is busy.".to_string())?
            .check(&folder, force)
    })
    .await
    .map_err(|_| "Could not check synced files.")?
}
#[tauri::command]
async fn save_workspace(
    state: State<'_, VaultState>,
    workspace: Value,
    expected: String,
    base: Option<Value>,
) -> Result<String, String> {
    match base {
        Some(base) => vault::save_merging(&root(&state)?, workspace, &expected, &base),
        None => vault::save(&root(&state)?, workspace, &expected),
    }
}
#[tauri::command]
async fn preserve_workspace_edits(
    state: State<'_, VaultState>,
    workspace: Value,
    base: Value,
) -> Result<vault::PreservedEdits, String> {
    let folder = root(&state)?;
    tauri::async_runtime::spawn_blocking(move || vault::preserve_edits(&folder, &workspace, &base))
        .await
        .map_err(|_| "Could not preserve unsaved edits.")?
}
/// A random identifier for this installation; it names this device's Finance log file.
fn device_id(app: &tauri::AppHandle) -> Result<String, String> {
    let path = app
        .path()
        .app_config_dir()
        .map_err(|_| "App settings are unavailable.")?
        .join("device.json");
    if let Some(id) = fs::read(&path)
        .ok()
        .and_then(|bytes| serde_json::from_slice::<Value>(&bytes).ok())
        .and_then(|data| data["id"].as_str().map(str::to_string))
    {
        return Ok(id);
    }
    let id = uuid::Uuid::new_v4().simple().to_string();
    vault::atomic_write(&path, &serde_json::to_vec(&json!({"id": id})).unwrap())?;
    Ok(id)
}
#[tauri::command]
async fn load_finance(
    app: tauri::AppHandle,
    state: State<'_, VaultState>,
) -> Result<Value, String> {
    let folder = root(&state)?;
    let device = device_id(&app)?;
    let revision = vault::finance_revision(&folder)?;
    let mut finance = vault::read_finance(&folder, &device)?;
    if vault::finance_revision(&folder)? != revision {
        return Err("Finance changed while loading. Wait for synchronization and reload.".into());
    }
    finance["revision"] = json!(revision);
    finance["device"] = json!(device);
    Ok(finance)
}
#[tauri::command]
async fn finance_revision(state: State<'_, VaultState>) -> Result<String, String> {
    vault::finance_revision(&root(&state)?)
}
#[tauri::command]
async fn append_finance(
    app: tauri::AppHandle,
    state: State<'_, VaultState>,
    line: String,
    template: Option<Vec<u8>>,
    retire_legacy: bool,
    expected_own_log: Option<String>,
    expected_template: Option<String>,
) -> Result<vault::SavedFinance, String> {
    vault::append_finance(
        &root(&state)?,
        &device_id(&app)?,
        &line,
        template.as_deref(),
        retire_legacy,
        expected_own_log.as_deref(),
        expected_template.as_deref(),
    )
}
#[tauri::command]
async fn compact_finance(
    app: tauri::AppHandle,
    state: State<'_, VaultState>,
    text: String,
    expected_own_log: String,
) -> Result<String, String> {
    vault::compact_finance(&root(&state)?, &device_id(&app)?, &text, &expected_own_log)
}
#[tauri::command]
async fn load_expense_plans(state: State<'_, VaultState>) -> Result<Value, String> {
    let folder = root(&state)?;
    tauri::async_runtime::spawn_blocking(move || vault::load_expense_plans(&folder))
        .await.map_err(|_| "Could not load planned expenses.")?
}
#[tauri::command]
async fn save_expense_plans(state: State<'_, VaultState>, text: String, expected: Option<String>) -> Result<String, String> {
    let folder = root(&state)?;
    tauri::async_runtime::spawn_blocking(move || vault::save_expense_plans(&folder, &text, expected.as_deref()))
        .await.map_err(|_| "Could not save planned expenses.")?
}
#[tauri::command]
async fn save_attachment(state: State<'_, VaultState>, request: tauri::ipc::Request<'_>) -> Result<String, String> {
    let tauri::ipc::InvokeBody::Raw(bytes) = request.body() else { return Err("Invalid image data.".into()) };
    let extension = request.headers().get("x-extension").and_then(|value| value.to_str().ok()).unwrap_or_default().to_string();
    let (folder, bytes) = (root(&state)?, bytes.clone());
    tauri::async_runtime::spawn_blocking(move || vault::save_attachment(&folder, &extension, &bytes))
        .await.map_err(|_| "Could not save image.")?
}
#[tauri::command]
async fn pick_attachment(app: tauri::AppHandle, state: State<'_, VaultState>) -> Result<Option<String>, String> {
    let folder = root(&state)?;
    let Some(file) = app.dialog().file().add_filter("Image", &["png", "jpg", "jpeg", "gif", "webp", "bmp"]).blocking_pick_file() else {
        return Ok(None);
    };
    let path = file.into_path().map_err(|_| "Could not open that file.")?;
    let extension = path.extension().map(|value| value.to_string_lossy().to_string()).unwrap_or_default();
    if fs::metadata(&path).map_err(|_| "Could not read that file.")?.len() > 20_000_000 {
        return Err("Images must be smaller than 20 MB.".into());
    }
    let bytes = fs::read(&path).map_err(|_| "Could not read that file.")?;
    tauri::async_runtime::spawn_blocking(move || vault::save_attachment(&folder, &extension, &bytes).map(Some))
        .await.map_err(|_| "Could not save image.")?
}
#[tauri::command]
async fn read_attachment(state: State<'_, VaultState>, note_id: String, source: String) -> Result<tauri::ipc::Response, String> {
    let folder = root(&state)?;
    tauri::async_runtime::spawn_blocking(move || vault::read_attachment(&folder, &note_id, &source).map(tauri::ipc::Response::new))
        .await.map_err(|_| "Could not read image.")?
}
#[tauri::command]
async fn open_document(app: tauri::AppHandle, extension: String) -> Result<Option<Value>, String> {
    if !["xlsx", "json"].contains(&extension.as_str()) {
        return Err("Unsupported file type.".into());
    }
    let Some(file) = app
        .dialog()
        .file()
        .add_filter("Noter file", &[&extension])
        .blocking_pick_file()
    else {
        return Ok(None);
    };
    let path = file.into_path().map_err(|_| "Could not open that file.")?;
    if fs::metadata(&path)
        .map_err(|_| "Could not read that file.")?
        .len()
        > if extension == "json" {
            100_000_000
        } else {
            10_000_000
        }
    {
        return Err(format!(
            "Choose a file smaller than {} MB.",
            if extension == "json" { 100 } else { 10 }
        ));
    }
    let bytes = fs::read(&path).map_err(|_| "Could not read that file.")?;
    Ok(Some(
        json!({"name":path.file_name().unwrap_or_default().to_string_lossy(),"bytes":bytes}),
    ))
}
#[tauri::command]
async fn save_document(
    app: tauri::AppHandle,
    name: String,
    bytes: Vec<u8>,
) -> Result<bool, String> {
    if bytes.len() > 100_000_000 {
        return Err("This export is too large.".into());
    }
    let extension = if name.ends_with(".xlsx") {
        "xlsx"
    } else if name.ends_with(".json") {
        "json"
    } else {
        return Err("Unsupported file type.".into());
    };
    let Some(file) = app
        .dialog()
        .file()
        .set_file_name(&name)
        .add_filter("Noter file", &[extension])
        .blocking_save_file()
    else {
        return Ok(false);
    };
    vault::atomic_write(
        &file
            .into_path()
            .map_err(|_| "Could not save to that location.")?,
        &bytes,
    )?;
    Ok(true)
}
#[tauri::command]
async fn unpack_workbook(
    bytes: Vec<u8>,
) -> Result<std::collections::BTreeMap<String, Vec<u8>>, String> {
    tauri::async_runtime::spawn_blocking(move || archive::unpack(&bytes))
        .await
        .map_err(|_| "Workbook reader failed.")?
}
#[tauri::command]
async fn pack_workbook(
    files: std::collections::BTreeMap<String, Vec<u8>>,
) -> Result<Vec<u8>, String> {
    tauri::async_runtime::spawn_blocking(move || archive::pack(files))
        .await
        .map_err(|_| "Workbook exporter failed.")?
}
#[cfg_attr(mobile, tauri::mobile_entry_point)]
pub fn run() {
    tauri::Builder::default()
        .plugin(tauri_plugin_dialog::init())
        .plugin(tauri_plugin_opener::init())
        .plugin(tauri_plugin_clipboard_manager::init())
        .manage(VaultState(Mutex::new(None)))
        .manage(RevisionState(Arc::new(Mutex::new(
            vault::RevisionProbe::default(),
        ))))
        .invoke_handler(tauri::generate_handler![
            unpack_workbook,
            pack_workbook,
            workspace_folder,
            read_last_section,
            save_last_section,
            read_theme,
            save_theme,
            read_view_state,
            save_view_state,
            choose_workspace_folder,
            load_workspace,
            missing_workspace_files,
            accept_missing_files,
            prune_backups,
            deleted_notes,
            save_workspace,
            preserve_workspace_edits,
            workspace_revision,
            load_finance,
            append_finance,
            compact_finance,
            finance_revision,
            load_expense_plans,
            save_expense_plans,
            open_document,
            save_document,
            save_attachment,
            pick_attachment,
            read_attachment
        ])
        .setup(|app| {
            let config = app.path().app_config_dir()?.join("vault.json");
            if let Ok(bytes) = fs::read(config) {
                if let Ok(data) = serde_json::from_slice::<Value>(&bytes) {
                    if let Some(path) = data["path"].as_str() {
                        *app.state::<VaultState>().0.lock().unwrap() = Some(PathBuf::from(path));
                    }
                }
            }
            use tauri::menu::{MenuBuilder, MenuItemBuilder, PredefinedMenuItem, SubmenuBuilder};
            let new_note = MenuItemBuilder::with_id("new-note", "New Note")
                .accelerator("CmdOrCtrl+N")
                .build(app)?;
            let save = MenuItemBuilder::with_id("save", "Save")
                .accelerator("CmdOrCtrl+S")
                .build(app)?;
            let folder =
                MenuItemBuilder::with_id("folder", "Choose Workspace Folder…").build(app)?;
            let reload = MenuItemBuilder::with_id("reload", "Reload Synced Files").build(app)?;
            let settings = MenuItemBuilder::with_id("settings", "Settings…")
                .accelerator("CmdOrCtrl+,")
                .build(app)?;
            let about = PredefinedMenuItem::about(app, Some("About Noter"), None)?;
            let file_menu = SubmenuBuilder::new(app, "File")
                .items(&[&new_note, &save])
                .separator()
                .items(&[&folder, &reload]);
            // macOS keeps About, Settings and Quit in the application menu; Windows and Linux
            // expect Settings and Exit under File and About under Help.
            #[cfg(target_os = "macos")]
            let (leading, file_menu, trailing) = {
                let quit = MenuItemBuilder::with_id("quit", "Quit Noter")
                    .accelerator("CmdOrCtrl+Q")
                    .build(app)?;
                let app_menu = SubmenuBuilder::new(app, "Noter")
                    .item(&about)
                    .item(&settings)
                    .separator()
                    .item(&PredefinedMenuItem::hide(app, None)?)
                    .item(&PredefinedMenuItem::hide_others(app, None)?)
                    .item(&PredefinedMenuItem::show_all(app, None)?)
                    .separator()
                    .item(&quit)
                    .build()?;
                (Some(app_menu), file_menu.build()?, None)
            };
            #[cfg(not(target_os = "macos"))]
            let (leading, file_menu, trailing) = {
                let quit = MenuItemBuilder::with_id("quit", "Exit").build(app)?;
                let file_menu = file_menu
                    .separator()
                    .item(&settings)
                    .separator()
                    .item(&quit)
                    .build()?;
                let help_menu = SubmenuBuilder::new(app, "Help").item(&about).build()?;
                (None, file_menu, Some(help_menu))
            };
            let edit_menu = SubmenuBuilder::new(app, "Edit")
                .item(&PredefinedMenuItem::undo(app, None)?)
                .item(&PredefinedMenuItem::redo(app, None)?)
                .separator()
                .item(&PredefinedMenuItem::cut(app, None)?)
                .item(&PredefinedMenuItem::copy(app, None)?)
                .item(&PredefinedMenuItem::paste(app, None)?)
                .item(&PredefinedMenuItem::select_all(app, None)?)
                .build()?;
            let menus = leading.iter().chain([&file_menu, &edit_menu]).chain(trailing.iter());
            app.set_menu(menus.fold(MenuBuilder::new(app), |menu, item| menu.item(item)).build()?)?;
            let theme = saved_theme(app.handle());
            if theme != "dark" {
                apply_theme(app.handle(), &theme);
            }
            app.on_menu_event(|app, event| {
                if event.id().as_ref() == "quit" {
                    if let Some(window) = app.get_webview_window("main") {
                        let _ = window.close();
                    }
                } else {
                    let _ = app.emit("desktop-command", event.id().as_ref());
                }
            });
            Ok(())
        })
        .run(tauri::generate_context!())
        .expect("Could not start Noter");
}
