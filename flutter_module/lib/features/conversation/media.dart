import 'dart:async';
import 'dart:io';
import 'dart:typed_data';

import 'package:flutter/material.dart';
import 'package:flutter_svg/flutter_svg.dart';
import 'package:mermaid_flutter/mermaid_flutter.dart';

import 'chat_actions.dart';
import 'conversation_copy.dart';

const _maxImageBytes = 12 * 1024 * 1024;

Future<void> saveDiagram(
  BuildContext context,
  String source,
  SaveFile save,
) async {
  final theme = MaterialMermaidTheme.fromTheme(Theme.of(context));
  try {
    if (source.length > 32768) throw const FormatException();
    final bytes = await renderToPng(source, theme: theme, pixelRatio: 1.5);
    if (context.mounted) await exportFile(context, save, 'png', bytes);
  } catch (_) {
    if (context.mounted) feedback(context, ConversationCopy.chartExportError);
  }
}

Future<void> _zoom(BuildContext context, Widget child, {VoidCallback? onSave}) {
  return showDialog<void>(
    context: context,
    useSafeArea: true,
    builder: (context) => Dialog.fullscreen(
      child: Column(
        children: [
          Row(
            children: [
              IconButton(
                tooltip: ConversationCopy.closePreview,
                onPressed: () => Navigator.pop(context),
                icon: const Icon(Icons.close_rounded),
              ),
              const Spacer(),
              if (onSave != null)
                IconButton(
                  tooltip: ConversationCopy.saveImage,
                  onPressed: onSave,
                  icon: const Icon(Icons.download_rounded),
                ),
            ],
          ),
          Expanded(
            child: InteractiveViewer(
              minScale: .5,
              maxScale: 8,
              child: Center(child: child),
            ),
          ),
        ],
      ),
    ),
  );
}

class Diagram extends StatelessWidget {
  const Diagram({super.key, required this.source, required this.svg});
  final String source;
  final bool svg;
  @override
  Widget build(BuildContext context) {
    const failure = Text(ConversationCopy.chartRenderError);
    if (source.length > 32768) return failure;
    // Diagrams are pure Flutter drawings. Never load scripts, external
    // resources, event handlers or HTML from an SVG suggestion.
    if (svg &&
        RegExp(
          r'<!|<\s*(script|foreignObject|image|style)\b|\bon\w+\s*=|href\s*=|url\(\s*[^#]',
          caseSensitive: false,
        ).hasMatch(source)) {
      return failure;
    }
    final view = svg
        ? SvgPicture.string(source, errorBuilder: (_, e, s) => failure)
        : MermaidDiagram(
            source: source,
            theme: MaterialMermaidTheme.fromTheme(Theme.of(context)),
            keepLastGoodSceneOnError: false,
            semanticNodes: true,
            errorBuilder: (context, error) => failure,
          );
    return Semantics(
      button: true,
      label: ConversationCopy.zoomChart,
      child: InkWell(
        onTap: () => _zoom(context, view),
        child: ConstrainedBox(
          constraints: const BoxConstraints(maxHeight: 340),
          child: view,
        ),
      ),
    );
  }
}

/// Image requests have no access to application credentials. Resolve and pin
/// the public endpoint before connecting. Never follow redirects.
bool publicImageAddress(InternetAddress value) {
  if (value.isLoopback || value.isLinkLocal || value.isMulticast) return false;
  final bytes = value.rawAddress;
  final a = bytes[0], b = bytes[1], c = bytes[2];
  if (bytes.length == 16) {
    // Only globally routed v6 addresses, excluding transition and documentation prefixes.
    return (a & 0xe0) == 0x20 &&
        !(a == 0x20 && b == 0x02) &&
        !(a == 0x20 &&
            b == 1 &&
            ((c == 0x0d && bytes[3] == 0xb8) || (c == 0 && bytes[3] == 0)));
  }
  return bytes.length == 4 &&
      !{0, 10, 127}.contains(a) &&
      a < 224 &&
      !(a == 100 && b >= 64 && b < 128) &&
      !(a == 169 && b == 254) &&
      !(a == 172 && b >= 16 && b <= 31) &&
      !(a == 192 &&
          (b == 168 || b == 0 && (c == 0 || c == 2) || b == 88 && c == 99)) &&
      !(a == 198 && (b == 18 || b == 19 || b == 51 && c == 100)) &&
      !(a == 203 && b == 0 && c == 113);
}

Future<Uint8List> _readImage(String source, HttpClient client) async {
  if (source.startsWith('data:image/') && source.length < 2 * _maxImageBytes) {
    final data = UriData.parse(source);
    if (!const {
      'image/png',
      'image/jpeg',
      'image/gif',
      'image/webp',
    }.contains(data.mimeType)) {
      throw const FormatException();
    }
    final bytes = data.contentAsBytes();
    if (bytes.length > _maxImageBytes) throw const FormatException();
    return bytes;
  }
  if (!webUrl(source) || Uri.parse(source).scheme != 'https') {
    throw const FormatException();
  }
  client
    ..connectionTimeout = const Duration(seconds: 8)
    ..findProxy = ((_) => 'DIRECT')
    ..connectionFactory = (uri, host, port) async {
      final addresses = await InternetAddress.lookup(uri.host);
      if (addresses.isEmpty || !addresses.every(publicImageAddress)) {
        throw const FormatException();
      }
      return Socket.startConnect(addresses.first, uri.port);
    };
  final request = await client.getUrl(Uri.parse(source));
  request.followRedirects = false;
  final response = await request.close();
  if (response.statusCode != 200 ||
      response.contentLength > _maxImageBytes ||
      response.headers.contentType?.primaryType != 'image') {
    throw const FormatException();
  }
  final bytes = BytesBuilder(copy: false);
  await for (final part in response) {
    if (bytes.length + part.length > _maxImageBytes) {
      throw const FormatException();
    }
    bytes.add(part);
  }
  return bytes.takeBytes();
}

class MessageImage extends StatefulWidget {
  const MessageImage({
    super.key,
    required this.url,
    required this.label,
    required this.save,
    required this.streaming,
  });
  final String url, label;
  final SaveFile save;
  final bool streaming;
  @override
  State<MessageImage> createState() => _MessageImageState();
}

class _MessageImageState extends State<MessageImage> {
  HttpClient? client;
  Future<Uint8List>? bytes;
  @override
  void initState() {
    super.initState();
    _load();
  }

  @override
  void didUpdateWidget(MessageImage old) {
    super.didUpdateWidget(old);
    if (old.url != widget.url || old.streaming != widget.streaming) _load();
  }

  void _load({bool requested = false}) {
    client?.close(force: true);
    if (widget.streaming ||
        (!requested && !widget.url.startsWith('data:image/'))) {
      bytes = null;
      return;
    }
    final source = HttpClient();
    client = source;
    bytes = _readImage(widget.url, source)
        .timeout(const Duration(seconds: 20))
        .whenComplete(() => source.close(force: true));
  }

  @override
  void dispose() {
    client?.close(force: true);
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final fallback = Text(
      widget.label.isEmpty ? ConversationCopy.imageUnavailable : widget.label,
    );
    if (widget.streaming) return fallback;
    if (bytes == null) {
      final target = Uri.tryParse(widget.url);
      if (!webUrl(widget.url) || target == null || target.scheme != 'https') {
        return fallback;
      }
      return OutlinedButton.icon(
        onPressed: () => setState(() => _load(requested: true)),
        icon: const Icon(Icons.image_outlined),
        label: Text(
          ConversationCopy.loadImage(target.host),
          maxLines: 2,
          overflow: TextOverflow.ellipsis,
        ),
      );
    }
    return FutureBuilder<Uint8List>(
      future: bytes,
      builder: (context, snapshot) {
        if (snapshot.hasError) return fallback;
        if (snapshot.connectionState != ConnectionState.done) {
          return const LinearProgressIndicator();
        }
        final data = snapshot.data;
        if (data == null || data.length < 12) return fallback;
        final ext = switch (data[0]) {
          0x89 => 'png',
          0xff => 'jpg',
          0x47 => 'gif',
          0x52 => 'webp',
          _ => null,
        };
        if (ext == null) return fallback;
        final picture = Image.memory(
          data,
          cacheWidth: 1600,
          fit: BoxFit.contain,
          semanticLabel: widget.label,
          errorBuilder: (_, e, s) => fallback,
        );
        return Semantics(
          button: true,
          label: ConversationCopy.viewImage,
          child: InkWell(
            onTap: () => _zoom(
              context,
              picture,
              onSave: () => exportFile(context, widget.save, ext, data),
            ),
            child: ClipRRect(
              borderRadius: BorderRadius.circular(18),
              child: picture,
            ),
          ),
        );
      },
    );
  }
}
