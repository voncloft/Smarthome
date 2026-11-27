#ifndef PHONESYNC_H
#define PHONESYNC_H
#include <QObject>
#include <QProcess>
#include <QTemporaryFile>
#include <QJsonObject>
class QWidget;
class PhoneSync : public QObject {
    Q_OBJECT
public:
    explicit PhoneSync(const QString &configDir, QObject *parent=nullptr);
    ~PhoneSync();
    void showPairing(QWidget *parent);
    void commandAccepted(const QString &device);
    bool desktopOwnsSchedules() const;
    bool mergeRoutines(const QJsonObject &base,const QJsonObject &local,QString *error);
signals:
    void refreshRequested();
    void routinesChanged();
    void diagnostic(const QString &message);
private:
    QString directory;
    QTemporaryFile helper;
    QProcess server;
    QByteArray buffer;
    bool ready=false;
};
#endif
