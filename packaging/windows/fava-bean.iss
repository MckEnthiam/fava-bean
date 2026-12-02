; Inno Setup : installateur Windows (installation pour l'utilisateur, sans droits admin)
#ifndef AppVersion
  #define AppVersion "0.0.0"
#endif

[Setup]
AppId={{6E0C2B7A-3F1D-4C55-9A3E-FA7AB3A11F00}
AppName=Fava Bean
AppVersion={#AppVersion}
AppPublisher=MckEnthiam
DefaultDirName={localappdata}\Programs\Fava Bean
DefaultGroupName=Fava Bean
DisableProgramGroupPage=yes
PrivilegesRequired=lowest
OutputDir=..\..\dist
OutputBaseFilename=FavaBean-{#AppVersion}-windows-setup
SetupIconFile=fava-bean.ico
UninstallDisplayIcon={app}\FavaBean.exe
Compression=lzma2
SolidCompression=yes
WizardStyle=modern

[Languages]
Name: "french"; MessagesFile: "compiler:Languages\French.isl"

[Tasks]
Name: "desktopicon"; Description: "{cm:CreateDesktopIcon}"; GroupDescription: "{cm:AdditionalIcons}"

[Files]
Source: "..\..\dist\FavaBean\*"; DestDir: "{app}"; Flags: ignoreversion recursesubdirs createallsubdirs

[Icons]
Name: "{group}\Fava Bean"; Filename: "{app}\FavaBean.exe"
Name: "{autodesktop}\Fava Bean"; Filename: "{app}\FavaBean.exe"; Tasks: desktopicon

[Run]
Filename: "{app}\FavaBean.exe"; Description: "{cm:LaunchProgram,Fava Bean}"; Flags: nowait postinstall skipifsilent
