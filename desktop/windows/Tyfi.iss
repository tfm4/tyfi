#ifndef AppVersion
  #error AppVersion must be supplied by the packaging script
#endif
#ifndef PayloadDirectory
  #define PayloadDirectory "..\..\.tools\releases\Tyfi-" + AppVersion + "-windows-x64\Tyfi"
#endif
#ifndef CompressionMethod
  #define CompressionMethod "lzma2"
#endif
[Setup]
AppId={{BFCC5327-55AC-42CC-9F31-3570178C95AB}
AppName=Tyfi
AppVersion={#AppVersion}
DefaultDirName={localappdata}\Programs\Tyfi
DefaultGroupName=Tyfi
UsePreviousGroup=no
PrivilegesRequired=lowest
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
MinVersion=10.0
AppMutex=Local\HearthDesktop
OutputDir=..\..\.tools\releases
OutputBaseFilename=Tyfi-{#AppVersion}-windows-x64-setup
Compression={#CompressionMethod}
SolidCompression=yes
UninstallDisplayIcon={app}\Tyfi.exe
[Files]
Source: "{#PayloadDirectory}\*"; DestDir: "{app}"; Flags: ignoreversion recursesubdirs createallsubdirs
[InstallDelete]
Type: files; Name: "{app}\Hearth.exe"
Type: files; Name: "{userprograms}\Hearth\Hearth.lnk"

[Icons]
Name: "{group}\Tyfi"; Filename: "{app}\Tyfi.exe"
[Run]
Filename: "{app}\Tyfi.exe"; Description: "Open Tyfi"; Flags: nowait postinstall skipifsilent

[Code]
function PrepareToInstall(var NeedsRestart: Boolean): String;
var
  Directory: String;
  Index: Integer;
begin
  Result := '';
  Directory := WizardDirValue;
  for Index := 1 to Length(Directory) do
    if Ord(Directory[Index]) > 127 then
    begin
      Result := 'Choose a Tyfi program folder with an ASCII path. Spaces are supported.';
      Exit;
    end;
end;
