import SwiftUI

struct ReceiverSheet: View {
    @EnvironmentObject var model: AppModel
    @Environment(\.presentationMode) private var presentationMode
    @State private var address = ""
    @State private var addressError = false

    var body: some View {
        NavigationView {
            List {
                Section {
                    if model.receivers.isEmpty {
                        HStack(spacing: 10) {
                            ProgressView()
                            Text("Looking for Vswitch or OBS on this network…")
                                .foregroundColor(.secondary)
                        }
                    }
                    ForEach(model.receivers) { r in
                        row(r)
                    }
                } header: {
                    Text("Receivers found")
                } footer: {
                    Text("Open Vswitch (it receives Vcam with nothing to install), or add a \"Vcast Screen Receiver\" source in OBS. The phone and the PC must be on the same Wi-Fi or hotspot (internet not needed).")
                }

                if let last = model.lastReceiver, !model.receivers.contains(last) {
                    Section(header: Text("Last used")) {
                        row(last)
                    }
                }

                Section {
                    TextField("192.168.1.20 or 192.168.1.20:48690", text: $address)
                        .keyboardType(.numbersAndPunctuation)
                        .autocapitalization(.none)
                        .disableAutocorrection(true)
                        .onSubmit(useAddress)
                    Button("Use this address", action: useAddress)
                        .disabled(address.trimmingCharacters(in: .whitespaces).isEmpty)
                    if addressError {
                        Text("Enter an IP address, optionally with :port").foregroundColor(.orange)
                    }
                } header: {
                    Text("Connect by address")
                } footer: {
                    Text("Vswitch shows its address under Sources. OBS shows it in the Vcast Screen Receiver's properties. Default port 48690.")
                }

                if model.broadcastBlocked {
                    Section {
                        Text("iOS blocks network broadcasts for this app, so it asks each address on your network directly. If your PC is not listed, connect by address.")
                            .font(.footnote)
                            .foregroundColor(.secondary)
                    }
                }
            }
            .navigationTitle("Receiver")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") { presentationMode.wrappedValue.dismiss() }
                }
            }
        }
        .navigationViewStyle(.stack)
    }

    private func row(_ r: ReceiverInfo) -> some View {
        Button {
            model.selected = r
            presentationMode.wrappedValue.dismiss()
        } label: {
            HStack {
                VStack(alignment: .leading) {
                    Text(r.name).foregroundColor(.primary)
                    Text(r.id).font(.caption).foregroundColor(.secondary)
                }
                Spacer()
                if model.selected == r {
                    Image(systemName: "checkmark").foregroundColor(.accentColor)
                }
            }
        }
    }

    private func useAddress() {
        if model.useAddress(address) {
            addressError = false
            presentationMode.wrappedValue.dismiss()
        } else {
            addressError = true
        }
    }
}
