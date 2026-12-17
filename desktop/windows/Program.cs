using System.Diagnostics;
using System.Net.Http;
using System.Security.Cryptography;
using System.Security.AccessControl;
using System.Security.Principal;
using System.Text;
using Microsoft.Web.WebView2.Core;
using Microsoft.Web.WebView2.WinForms;

namespace TyfiDesktop;
internal static class Program {
 [STAThread] static void Main(string[] args) {
  ApplicationConfiguration.Initialize();using var mutex=new Mutex(true,"Local\\HearthDesktop",out bool first);
  if(!first){MessageBox.Show("Tyfi is already running for this Windows user.","Tyfi");return;}
  Application.Run(new TyfiWindow(args));
 }
}
sealed class PasswordDialog:Form {
 readonly TextBox password=new(){UseSystemPasswordChar=true,Dock=DockStyle.Top},confirm=new(){UseSystemPasswordChar=true,Dock=DockStyle.Top};
 public string Password=>password.Text;
 public PasswordDialog(string title){Text=title;Width=460;Height=270;StartPosition=FormStartPosition.CenterParent;FormBorderStyle=FormBorderStyle.FixedDialog;MaximizeBox=false;MinimizeBox=false;
 var panel=new FlowLayoutPanel{Dock=DockStyle.Fill,FlowDirection=FlowDirection.TopDown,Padding=new Padding(18),WrapContents=false};
 panel.Controls.Add(new Label{Text="Username: household. Choose a password of 14+ characters,\nat most 72 UTF-8 bytes, with no surrounding spaces.",AutoSize=true});
 panel.Controls.Add(new Label{Text="Password",AutoSize=true});password.Width=390;panel.Controls.Add(password);panel.Controls.Add(new Label{Text="Confirm password",AutoSize=true});confirm.Width=390;panel.Controls.Add(confirm);
 var save=new Button{Text="Save password",AutoSize=true};save.Click+=(_,_)=>{if(password.Text!=confirm.Text||password.Text.Trim()!=password.Text||password.Text.Length<14||Encoding.UTF8.GetByteCount(password.Text)>72){MessageBox.Show("Passwords must match and meet the displayed length requirements.");return;}DialogResult=DialogResult.OK;Close();};panel.Controls.Add(save);Controls.Add(panel);AcceptButton=save;
 }
}
sealed class TyfiWindow:Form {
 readonly string data,resources;readonly bool smoke;readonly Label status=new(){Text="Starting your private local workspace…",Dock=DockStyle.Fill,TextAlign=ContentAlignment.MiddleCenter};
 readonly WebView2 web=new(){Dock=DockStyle.Fill};Process? supervisor;Uri? home,control;bool closing;
 public TyfiWindow(string[] args){Text="Tyfi — Household Finance";Width=1280;Height=850;MinimumSize=new Size(820,640);StartPosition=FormStartPosition.CenterScreen;smoke=args.Contains("--smoke-test");
  data = args.FirstOrDefault(argument => argument.StartsWith("--data=", StringComparison.Ordinal))?[7..] ?? DefaultDataDirectory();
  resources = Path.Combine(AppContext.BaseDirectory, "resources");
 var menu=new MenuStrip();var app=new ToolStripMenuItem("Tyfi");app.DropDownItems.Add("Back Up Now",null,async(_,_)=>await Maintenance("backup"));app.DropDownItems.Add("Restore or Import Encrypted Backup…",null,async(_,_)=>await Restore());app.DropDownItems.Add("Reset Household Password…",null,async(_,_)=>{using var d=new PasswordDialog("Reset household password");if(d.ShowDialog(this)==DialogResult.OK)await Maintenance("password",new(){["password"]=d.Password});});app.DropDownItems.Add("Show Data and Backups",null,(_,_)=>Process.Start(new ProcessStartInfo("explorer.exe",data){UseShellExecute=true}));app.DropDownItems.Add("Reload Dashboard",null,(_,_)=>web.Reload());app.DropDownItems.Add("Quit",null,(_,_)=>Close());menu.Items.Add(app);MainMenuStrip=menu;Controls.Add(web);Controls.Add(status);Controls.Add(menu);Shown+=async(_,_)=>await Start();FormClosing+=OnClosing;
 }
 static string DefaultDataDirectory() {
  string local = Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData);
  string current = Path.Combine(local, "Tyfi");
  string previous = Path.Combine(local, "Hearth");
  return !Directory.Exists(current) && Directory.Exists(previous) ? previous : current;
 }
 async Task Start(){try{
  if(resources.Any(c=>c>127)){Environment.ExitCode=1;status.Text="Move the Tyfi program folder to a path with ASCII characters. Spaces are supported.";if(smoke)Close();return;}
  Directory.CreateDirectory(data);
  var owner=WindowsIdentity.GetCurrent().User??throw new Exception("Windows identity unavailable");
  foreach(string directory in new[]{data,Path.Combine(data,"secrets")}){
   Directory.CreateDirectory(directory);var permissions=new DirectorySecurity();permissions.SetAccessRuleProtection(true,false);permissions.SetOwner(owner);permissions.AddAccessRule(new FileSystemAccessRule(owner,FileSystemRights.FullControl,InheritanceFlags.ContainerInherit|InheritanceFlags.ObjectInherit,PropagationFlags.None,AccessControlType.Allow));new DirectoryInfo(directory).SetAccessControl(permissions);
  }
  string passwordFile=Path.Combine(data,"secrets","household_password");
  if(!File.Exists(passwordFile)){if(smoke)throw new Exception("Isolated smoke credentials required");using var dialog=new PasswordDialog("Welcome to Tyfi");if(dialog.ShowDialog(this)!=DialogResult.OK){Close();return;}await File.WriteAllTextAsync(passwordFile,dialog.Password);}
  try{CoreWebView2Environment.GetAvailableBrowserVersionString();}catch(WebView2RuntimeNotFoundException){status.Text="Installing the bundled Microsoft WebView2 runtime…";string installer=Path.Combine(resources,"MicrosoftEdgeWebView2RuntimeInstallerX64.exe");
   string command="$s=Get-AuthenticodeSignature -LiteralPath '"+installer.Replace("'","''")+"'; if($s.Status -ne 'Valid' -or $s.SignerCertificate.Subject -notmatch 'Microsoft Corporation'){exit 1}";
   var verify=new ProcessStartInfo("powershell.exe"){UseShellExecute=false,CreateNoWindow=true};verify.ArgumentList.Add("-NoProfile");verify.ArgumentList.Add("-NonInteractive");verify.ArgumentList.Add("-Command");verify.ArgumentList.Add(command);using(var check=Process.Start(verify)!){await check.WaitForExitAsync();if(check.ExitCode!=0)throw new Exception("Microsoft runtime signature failed");}
   using var install=Process.Start(new ProcessStartInfo(installer,"/silent /install"){UseShellExecute=false,CreateNoWindow=true})!;await install.WaitForExitAsync();if(install.ExitCode!=0)throw new Exception("WebView2 installation failed");
  }
  status.Text="Preparing your private local database…";
  var start=new ProcessStartInfo(Path.Combine(resources,"java","bin","java.exe")){UseShellExecute=false,CreateNoWindow=true};foreach(string arg in new[]{"-Xmx768m","--add-modules","jdk.httpserver","-cp",Path.Combine(resources,"standalone.jar"),"local.household.desktop.Standalone",resources,data})start.ArgumentList.Add(arg);supervisor=Process.Start(start)??throw new Exception("Runtime could not start");
  for(int i=0;i<240;i++){if(supervisor.HasExited)throw new Exception("Runtime startup failed");string address=Path.Combine(data,"runtime","address");if(File.Exists(address)){string[] lines=await File.ReadAllLinesAsync(address);if(lines.Length==2&&Uri.TryCreate(lines[0],UriKind.Absolute,out var appUri)&&Uri.TryCreate(lines[1],UriKind.Absolute,out var controlUri)&&appUri.Host=="127.0.0.1"&&controlUri.Host=="127.0.0.1"&&appUri.Scheme=="http"&&controlUri.Scheme=="http"){home=appUri;control=controlUri;break;}}await Task.Delay(500);}if(home==null)throw new Exception("Runtime did not become ready");
  var environment=await CoreWebView2Environment.CreateAsync(null,Path.Combine(data,"WebView2"));await web.EnsureCoreWebView2Async(environment);web.CoreWebView2.Settings.IsWebMessageEnabled=false;
  web.CoreWebView2.NavigationStarting+=(_,e)=>{if(!Local(e.Uri)&&!e.Uri.StartsWith("blob:"+home.GetLeftPart(UriPartial.Authority)+"/")){e.Cancel=true;if(Uri.TryCreate(e.Uri,UriKind.Absolute,out var uri)&&uri.Scheme=="https"&&e.IsUserInitiated)Process.Start(new ProcessStartInfo(uri.ToString()){UseShellExecute=true});}};
  web.CoreWebView2.NewWindowRequested+=(_,e)=>{e.Handled=true;if(Local(e.Uri))web.CoreWebView2.Navigate(e.Uri);else if(Uri.TryCreate(e.Uri,UriKind.Absolute,out var uri)&&uri.Scheme=="https"&&e.IsUserInitiated)Process.Start(new ProcessStartInfo(uri.ToString()){UseShellExecute=true});};
  web.CoreWebView2.DownloadStarting+=(_,e)=>{using var save=new SaveFileDialog{FileName=Path.GetFileName(e.ResultFilePath),OverwritePrompt=true};if(save.ShowDialog(this)==DialogResult.OK){e.ResultFilePath=save.FileName;e.Handled=true;}else e.Cancel=true;};
  web.CoreWebView2.NavigationCompleted+=async(_,e)=>{if(!e.IsSuccess)return;status.Visible=false;if(smoke){for(int i=0;i<50;i++){if(await web.CoreWebView2.ExecuteScriptAsync("document.title.includes('Tyfi') && document.querySelector('#root')?.children.length > 0")=="true"){await File.WriteAllTextAsync(Path.Combine(data,"smoke-result.txt"),"PASS");Close();return;}await Task.Delay(100);}Environment.ExitCode=1;Close();}};
  web.CoreWebView2.Navigate(home.ToString());
 }catch{Environment.ExitCode=1;status.Text="Tyfi could not start. Your data remains saved. Close other copies, check free disk space, and try again. Data location: "+data;if(smoke)Close();}}
 bool Local(string url)=>Uri.TryCreate(url,UriKind.Absolute,out var uri)&&home!=null&&uri.Scheme=="http"&&uri.Host=="127.0.0.1"&&uri.Port==home.Port&&string.IsNullOrEmpty(uri.UserInfo);
 async Task<string> Control(string path,Dictionary<string,string>? fields=null){if(control==null)throw new Exception("Not ready");using var http=new HttpClient{Timeout=TimeSpan.FromMinutes(5)};http.DefaultRequestHeaders.Add("X-Tyfi-Control",(await File.ReadAllTextAsync(Path.Combine(data,"secrets","control_token"))).Trim());using var result=await http.PostAsync(new Uri(control,path),new FormUrlEncodedContent(fields??new()));string message=await result.Content.ReadAsStringAsync();if(!result.IsSuccessStatusCode)throw new Exception(message);return message;}
 async Task Maintenance(string path,Dictionary<string,string>? fields=null){try{string message=await Control(path,fields);MessageBox.Show(this,message,"Tyfi maintenance");web.Reload();}catch{MessageBox.Show(this,"The operation could not complete. Existing data and recovery files are preserved. Check the selected backup/key or try again.","Tyfi");}}
 string? Pick(string title){using var dialog=new OpenFileDialog{Title=title,CheckFileExists=true,Multiselect=false};return dialog.ShowDialog(this)==DialogResult.OK?dialog.FileName:null;}
 async Task Restore(){if(MessageBox.Show(this,"Restore a trusted encrypted household backup? Tyfi first preserves your current database. Afterwards, sign in using the login from that backup.","Restore household",MessageBoxButtons.OKCancel)!=DialogResult.OK)return;string? backup=Pick("Select the encrypted household backup"),key=backup==null?null:Pick("Select its backup_key"),token=key==null?null:Pick("Select the original token_key");if(backup!=null&&key!=null&&token!=null)await Maintenance("restore",new(){["confirmation"]="RESTORE_HOUSEHOLD",["backup"]=backup,["key"]=key,["tokenKey"]=token});}
 async void OnClosing(object? sender,FormClosingEventArgs e){if(closing)return;closing=true;if(supervisor is {HasExited:false}){e.Cancel=true;try{await Control("shutdown");await supervisor.WaitForExitAsync().WaitAsync(TimeSpan.FromSeconds(35));}catch{if(!supervisor.HasExited)supervisor.Kill();}Close();}}
}
