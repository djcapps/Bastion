// Task Scheduler's GUI host waits here while Bastion serves in a hidden console.
function validPort(value) {
    return /^[0-9]{1,5}$/.test(value) && Number(value) <= 65535;
}

try {
    var args = WScript.Arguments;
    if (args.length !== 2 || !validPort(args.Item(0)) || !validPort(args.Item(1))) {
        WScript.Quit(2);
    }

    var files = new ActiveXObject("Scripting.FileSystemObject");
    var shell = new ActiveXObject("WScript.Shell");
    shell.CurrentDirectory = files.GetParentFolderName(WScript.ScriptFullName);
    var command = '".\\bastion-agent.exe" serve --port ' + args.Item(0) +
        ' --portal-port ' + args.Item(1) + ' --no-browser';
    WScript.Quit(shell.Run(command, 0, true));
} catch (error) {
    WScript.Quit(1);
}
