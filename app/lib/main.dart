import 'package:material_ui/material_ui.dart';

import 'app_info.dart';
import 'ui/home_page.dart';
import 'ui/theme.dart';

void main() {
  runApp(const YukiVaultApp());
}

class YukiVaultApp extends StatelessWidget {
  const YukiVaultApp({super.key});

  @override
  Widget build(BuildContext context) {
    return MaterialApp(
      title: appName,
      debugShowCheckedModeBanner: false,
      theme: buildAppTheme(),
      home: const HomePage(),
    );
  }
}
